const TARGET_RATE = 16000;

class SalusVoiceCapture extends AudioWorkletProcessor {
    constructor() {
        super();
        this.frame = new Float32Array(320);
        this.offset = 0;
        this.remainingWeight = sampleRate;
        this.weightedSample = 0;
    }

    append(sample) {
        this.frame[this.offset++] = sample;
        if (this.offset === this.frame.length) {
            this.port.postMessage(this.frame, [this.frame.buffer]);
            this.frame = new Float32Array(320);
            this.offset = 0;
        }
    }

    process(inputs) {
        const channel = inputs[0]?.[0];
        if (!channel) return true;
        for (const sample of channel) {
            // Weight the input sample by how much of each 16 kHz interval it covers.
            // Carry fractional intervals across render blocks so the recording does not drift.
            let availableWeight = TARGET_RATE;
            while (availableWeight > 0) {
                const weight = Math.min(availableWeight, this.remainingWeight);
                this.weightedSample += sample * weight;
                this.remainingWeight -= weight;
                availableWeight -= weight;
                if (this.remainingWeight === 0) {
                    this.append(this.weightedSample / sampleRate);
                    this.remainingWeight = sampleRate;
                    this.weightedSample = 0;
                }
            }
        }
        return true;
    }
}

registerProcessor('salus-voice-capture', SalusVoiceCapture);
