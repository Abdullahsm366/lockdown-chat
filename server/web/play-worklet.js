"use strict";
// Plays the sound of a call. A little of it waits here, because it does not arrive evenly.
registerProcessor("play", class extends AudioWorkletProcessor {
  constructor() {
    super(); this.list = []; this.have = 0; this.at = 0; this.want = 3840; this.run = false; // 80 ms
    this.port.onmessage = ({ data }) => { this.list.push(data); this.have += data.length; while (this.have > this.want + 14400 && this.list.length > 1) { this.have -= this.list.shift().length - this.at; this.at = 0; } }; // late sound is left out
  }
  process(_, outputs) {
    const out = outputs[0][0];
    if (!this.run) { if (this.have < this.want) return true; this.run = true; }
    for (let i = 0; i < out.length; i++) {
      if (!this.list.length) { this.run = false; this.have = 0; this.want = Math.min(this.want + 960, 9600); break; } // it ran dry, so wait for a little more next time
      out[i] = this.list[0][this.at++]; this.have--;
      if (this.at >= this.list[0].length) { this.list.shift(); this.at = 0; }
    }
    return true;
  }
});
