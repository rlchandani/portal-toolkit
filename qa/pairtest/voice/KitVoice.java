/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package kit.voice;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;

/**
 * A voice for the emulator, whose image has none. It "speaks" a second of silence, whatever it is asked to say: the test does not listen,
 * it reads in Android's own notes which app played something.
 */
public final class KitVoice extends TextToSpeechService {
    private static final int RATE = 16000;

    @Override
    protected int onIsLanguageAvailable(String language, String country, String variant) {
        return TextToSpeech.LANG_COUNTRY_AVAILABLE;
    }

    @Override
    protected String[] onGetLanguage() {
        return new String[] {"eng", "USA", ""};
    }

    @Override
    protected int onLoadLanguage(String language, String country, String variant) {
        return TextToSpeech.LANG_COUNTRY_AVAILABLE;
    }

    @Override
    protected void onStop() {
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        callback.start(RATE, AudioFormat.ENCODING_PCM_16BIT, 1);
        byte[] silence = new byte[Math.min(callback.getMaxBufferSize(), 3200)];
        for (int sent = 0; sent < RATE * 2; sent += silence.length) {
            if (callback.audioAvailable(silence, 0, silence.length) != TextToSpeech.SUCCESS) return;
        }
        callback.done();
    }
}
