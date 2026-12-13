// "8D audio": the same effect as the Android app's EightDEffect.kt.
const MAX_EAR_DELAY_S = 0.0006;
const WIDTH = 0.92;
const LEVEL = Math.SQRT2 * 0.85;

class EightD extends AudioWorkletProcessor {
  constructor() {
    super();
    this.enabled = false;
    this.seconds = 8;
    this.angle = 0;
    this.mix = 0;
    this.lowPass = 0;
    this.delay = new Float32Array(Math.floor(sampleRate * MAX_EAR_DELAY_S) + 2);
    this.delayPos = 0;
    this.echo = new Float32Array(Math.floor(sampleRate * 0.045));
    this.echoPos = 0;
    this.port.onmessage = (e) => { this.enabled = e.data.enabled; this.seconds = Math.max(1, e.data.seconds); };
  }

  process(inputs, outputs) {
    const input = inputs[0], out = outputs[0];
    if (!input.length) return true;
    const L = input[0], R = input[1] || input[0];
    if (!this.enabled && this.mix === 0) { out[0].set(L); out[1].set(R); return true; }
    const n = this.delay.length;
    for (let i = 0; i < L.length; i++) {
      this.mix = this.enabled ? Math.min(1, this.mix + 1 / (sampleRate * 0.3)) : Math.max(0, this.mix - 1 / (sampleRate * 0.3));
      this.angle = (this.angle + (2 * Math.PI) / (this.seconds * sampleRate)) % (2 * Math.PI);
      const pan = Math.sin(this.angle);
      const behind = Math.max(0, -Math.cos(this.angle));

      let source = (L[i] + R[i]) * 0.5;
      this.lowPass += 0.35 * (source - this.lowPass);
      source += (this.lowPass - source) * behind * 0.7;
      source *= 1 - 0.2 * behind;

      this.delay[this.delayPos] = source;
      const lag = sampleRate * MAX_EAR_DELAY_S * Math.abs(pan);
      const whole = Math.floor(lag);
      const a = this.delay[(this.delayPos - whole + n) % n];
      const b = this.delay[(this.delayPos - whole - 1 + 2 * n) % n];
      const late = a + (b - a) * (lag - whole);
      this.delayPos = (this.delayPos + 1) % n;

      const position = (pan * WIDTH + 1) * (Math.PI / 4);
      const tail = this.echo[this.echoPos];
      this.echo[this.echoPos] = source + tail * 0.3;
      this.echoPos = (this.echoPos + 1) % this.echo.length;

      const wetL = (pan > 0 ? late : source) * Math.cos(position) * LEVEL + tail * 0.12;
      const wetR = (pan < 0 ? late : source) * Math.sin(position) * LEVEL + tail * 0.12;
      out[0][i] = L[i] + (wetL - L[i]) * this.mix;
      out[1][i] = R[i] + (wetR - R[i]) * this.mix;
    }
    return true;
  }
}
registerProcessor('eightd', EightD);
