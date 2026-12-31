"use strict";
// Passes the sound of the microphone on in pieces of 20 ms (960 samples at 48 kHz).
registerProcessor("mic", class extends AudioWorkletProcessor {
  constructor() { super(); this.piece = new Float32Array(960); this.n = 0; }
  process(inputs) {
    const x = inputs[0][0];
    if (x) for (const v of x) { this.piece[this.n++] = v; if (this.n === 960) { this.port.postMessage(this.piece); this.piece = new Float32Array(960); this.n = 0; } }
    return true;
  }
});
