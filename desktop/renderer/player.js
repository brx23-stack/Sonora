// The audio engine: two "decks" (so songs can crossfade) feeding one chain of effects.
'use strict';

const EQ_BANDS = [60, 230, 910, 3600, 14000];

class Player {
  constructor(settings, lookup, notify) {
    this.settings = settings;
    this.lookup = lookup; // path -> song
    this.notify = notify; // (event) => void
    this.queue = [];
    this.original = [];
    this.index = -1;
    this.playing = false;
    this.fading = null;
    this.errors = 0;

    const ctx = (this.ctx = new AudioContext());
    this.input = ctx.createGain();
    this.filters = EQ_BANDS.map((f, i) => {
      const node = ctx.createBiquadFilter();
      node.type = i === 0 ? 'lowshelf' : i === EQ_BANDS.length - 1 ? 'highshelf' : 'peaking';
      node.frequency.value = f;
      node.Q.value = 1;
      return node;
    });
    this.bass = ctx.createBiquadFilter();
    this.bass.type = 'lowshelf';
    this.bass.frequency.value = 120;
    this.analyser = ctx.createAnalyser();
    this.analyser.fftSize = 1024;
    this.analyser.smoothingTimeConstant = 0.75;
    this.master = ctx.createGain();

    let node = this.input;
    for (const next of [...this.filters, this.bass]) { node.connect(next); node = next; }
    this.effectsOut = node;
    node.connect(this.analyser);
    this.analyser.connect(this.master);
    this.master.connect(ctx.destination);

    this.decks = [this.makeDeck(), this.makeDeck()];
    this.active = 0;
    this.applySettings();
    setInterval(() => this.tick(), 100);
  }

  // The 8D effect runs in its own audio thread; playback works without it if it can't load.
  async init() {
    try {
      // Loaded as a blob: worklets don't reliably load straight from the app's own address on every WebView2.
      const source = await (await fetch('eightd-worklet.js')).blob();
      await this.ctx.audioWorklet.addModule(URL.createObjectURL(source));
      this.eightD = new AudioWorkletNode(this.ctx, 'eightd', { outputChannelCount: [2] });
      this.effectsOut.disconnect();
      this.effectsOut.connect(this.eightD);
      this.eightD.connect(this.analyser);
      this.applySettings();
    } catch (e) {
      console.error(e);
    }
  }

  makeDeck() {
    const audio = new Audio();
    audio.preload = 'auto';
    audio.preservesPitch = true;
    const source = this.ctx.createMediaElementSource(audio);
    const replay = this.ctx.createGain();
    const fade = this.ctx.createGain();
    source.connect(replay).connect(fade).connect(this.input);
    const deck = { audio, replay, fade, path: null };
    audio.addEventListener('ended', () => { if (deck === this.deck && !this.fading) this.advance(true); });
    audio.addEventListener('error', () => { if (deck === this.deck && deck.path) this.failed(); });
    audio.addEventListener('loadedmetadata', () => { audio.playbackRate = this.settings.speed; this.notify('time'); });
    audio.addEventListener('playing', () => { this.errors = 0; });
    return deck;
  }

  get deck() { return this.decks[this.active]; }
  get current() { return this.queue[this.index] || null; }
  get position() { return this.deck.audio.currentTime || 0; }
  get duration() {
    const d = this.deck.audio.duration;
    return isFinite(d) ? d : this.lookup(this.current)?.duration || 0;
  }

  applySettings() {
    const s = this.settings;
    this.filters.forEach((f, i) => { f.gain.value = s.eqOn ? s.eq[i] : 0; });
    this.bass.gain.value = s.eqOn ? s.bass : 0;
    this.master.gain.value = s.volume;
    for (const d of this.decks) {
      d.audio.playbackRate = s.speed;
      d.audio.defaultPlaybackRate = s.speed;
      d.replay.gain.value = this.volumeFor(d.path);
    }
    this.eightD?.port.postMessage({ enabled: s.eightD, seconds: s.eightDSeconds });
  }

  volumeFor(path) {
    return this.settings.replayGain ? Logic.replayVolume(this.lookup(path)?.gain) : 1;
  }

  load(deck, path, at = 0) {
    deck.path = path;
    deck.replay.gain.value = this.volumeFor(path);
    deck.audio.src = (path.startsWith('online:') ? '/stream?p=' + encodeURIComponent(path.slice(7)) : '/media?p=' + encodeURIComponent(path));
    deck.audio.playbackRate = this.settings.speed;
    if (at > 0) deck.audio.currentTime = at;
  }

  unload(deck) {
    deck.path = null;
    deck.audio.pause();
    deck.audio.removeAttribute('src');
    deck.audio.load();
  }

  // Ends a running crossfade straight away, keeping the new song.
  settle() {
    if (!this.fading) return;
    clearTimeout(this.fading);
    this.fading = null;
    this.unload(this.decks[1 - this.active]);
    this.deck.fade.gain.cancelScheduledValues(0);
    this.deck.fade.gain.value = 1;
  }

  start(at = 0, autoplay = true) {
    this.settle();
    const path = this.current;
    if (!path) return;
    this.deck.fade.gain.value = 1;
    this.load(this.deck, path, at);
    if (autoplay) this.resume(); else { this.playing = false; this.notify('state'); }
    this.notify('song');
  }

  resume() {
    if (!this.current) return;
    if (!this.deck.path) this.load(this.deck, this.current);
    this.ctx.resume();
    this.playing = true;
    this.deck.audio.play().catch((e) => { if (e.name === 'NotAllowedError') { this.playing = false; this.notify('state'); } });
    this.notify('state');
  }

  pause() {
    this.settle();
    this.playing = false;
    this.deck.audio.pause();
    this.notify('state');
  }

  toggle() { if (this.playing) this.pause(); else this.resume(); }

  play(paths, index = 0) {
    if (!paths.length) return;
    this.original = [...paths];
    this.queue = [...paths];
    this.index = index;
    if (this.settings.shuffle) this.shuffleQueue();
    this.errors = 0;
    this.start();
    this.notify('queue');
  }

  shuffleQueue() {
    const current = this.current;
    const rest = this.queue.filter((_, i) => i !== this.index);
    for (let i = rest.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [rest[i], rest[j]] = [rest[j], rest[i]];
    }
    this.queue = current ? [current, ...rest] : rest;
    this.index = current ? 0 : -1;
  }

  setShuffle(on) {
    this.settings.shuffle = on;
    const current = this.current;
    if (on) this.shuffleQueue();
    else {
      this.queue = [...this.original];
      this.index = current ? this.queue.indexOf(current) : -1;
    }
    this.notify('queue');
  }

  nextIndex() {
    if (this.index + 1 < this.queue.length) return this.index + 1;
    return this.settings.repeat === 'all' && this.queue.length ? 0 : -1;
  }

  advance(automatic) {
    if (automatic && this.settings.repeat === 'one') { this.start(); return; }
    const next = this.nextIndex();
    if (next < 0) {
      if (automatic) { this.playing = false; this.notify('state'); }
      return;
    }
    this.index = next;
    this.start(0, automatic ? true : this.playing);
  }

  next() { this.advance(false); }

  previous() {
    if (this.position > 3 || (this.index === 0 && this.settings.repeat !== 'all')) { this.seek(0); return; }
    this.index = (this.index - 1 + this.queue.length) % this.queue.length;
    this.start(0, this.playing);
  }

  seek(seconds) {
    this.settle();
    if (this.current && !this.deck.path) this.load(this.deck, this.current);
    this.deck.audio.currentTime = Math.max(0, seconds);
    this.notify('time');
  }

  jump(index) { this.index = index; this.start(); }

  // ---- Queue editing ----

  playNext(path) {
    if (!this.current) return this.play([path]);
    this.queue.splice(this.index + 1, 0, path);
    this.original.push(path);
    this.notify('queue');
  }

  add(path) {
    if (!this.current) return this.play([path]);
    this.queue.push(path);
    this.original.push(path);
    this.notify('queue');
  }

  remove(index) {
    if (index === this.index) return;
    const [path] = this.queue.splice(index, 1);
    const i = this.original.indexOf(path);
    if (i >= 0) this.original.splice(i, 1);
    if (index < this.index) this.index--;
    this.notify('queue');
  }

  move(from, to) {
    if (to < 0 || to >= this.queue.length || from === to) return;
    const current = this.index;
    const [path] = this.queue.splice(from, 1);
    this.queue.splice(to, 0, path);
    if (from === current) this.index = to;
    else if (from < current && to >= current) this.index--;
    else if (from > current && to <= current) this.index++;
    this.notify('queue');
  }

  clearUpcoming() {
    this.queue.length = this.index + 1;
    this.original = [...this.queue];
    this.notify('queue');
  }

  restore(resume) {
    if (!resume?.queue?.length) return;
    const queue = resume.queue.filter((p) => this.lookup(p));
    if (!queue.length) return;
    this.queue = queue;
    this.original = (resume.original || resume.queue).filter((p) => this.lookup(p));
    const found = queue.indexOf(resume.current);
    this.index = Math.max(0, found);
    this.start(found >= 0 ? resume.position : 0, false);
    this.notify('queue');
  }

  snapshot() {
    return this.current ? { queue: this.queue, original: this.original, current: this.current, position: this.position } : null;
  }

  failed() {
    this.errors++;
    this.notify('error');
    if (this.errors < this.queue.length && this.nextIndex() >= 0) {
      this.index = this.nextIndex();
      this.start(0, this.playing);
    } else {
      this.playing = false;
      this.notify('state');
    }
  }

  tick() {
    if (!this.playing) return;
    this.notify('time');
    const s = this.settings;
    const audio = this.deck.audio;
    if (!s.crossfade || this.fading || s.repeat === 'one' || !isFinite(audio.duration)) return;
    const next = this.nextIndex();
    if (next < 0 || next === this.index) return;
    const fade = Math.min(s.crossfadeSeconds, audio.duration / 3 / s.speed);
    const remaining = (audio.duration - audio.currentTime) / s.speed;
    if (fade < 1 || remaining > fade || remaining < 0.3) return;
    this.crossfade(next, remaining);
  }

  crossfade(next, seconds) {
    const old = this.deck;
    this.active = 1 - this.active;
    this.index = next;
    this.load(this.deck, this.current);
    // Equal-power curves keep the loudness steady while the two songs overlap.
    const curve = Array.from({ length: 32 }, (_, i) => Math.sin((i / 31) * (Math.PI / 2)));
    const now = this.ctx.currentTime;
    this.deck.fade.gain.setValueCurveAtTime(new Float32Array(curve), now, seconds);
    old.fade.gain.setValueCurveAtTime(new Float32Array([...curve].reverse()), now, seconds);
    this.deck.audio.play().catch(() => {});
    this.fading = setTimeout(() => {
      this.fading = null;
      this.unload(old);
      this.deck.fade.gain.cancelScheduledValues(0);
      this.deck.fade.gain.value = 1;
      old.fade.gain.cancelScheduledValues(0);
      old.fade.gain.value = 1;
    }, seconds * 1000 + 50);
    this.notify('song');
  }
}
