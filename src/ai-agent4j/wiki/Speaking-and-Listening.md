# Speaking and listening

An agent can answer out loud and take a question as a recording. Speech comes from a `TextToSpeechProvider`, hearing from a `SpeechToTextProvider`; both are small interfaces, so a new voice is a new class and nothing else changes. Three vendors are built in, all on the shared HTTP layer with no vendor SDK.

| Vendor | Speaks | Hears | Audio it returns | Good for |
|---|---|---|---|---|
| Sarvam | `SarvamTextToSpeechProvider` | `SarvamAudioProvider` | WAV | Indian languages ([Sarvam guide](../docs/SARVAM.md)) |
| OpenAI | `OpenAiTextToSpeechProvider.openai(config)` | `OpenAiTranscriptionProvider.openai(config)` | MP3 | Many languages; translation of speech into English |
| xAI | `OpenAiTextToSpeechProvider.xai(config)` | `OpenAiTranscriptionProvider.xai(config)` | MP3 | Many languages; reports the language it heard |

## An agent that talks

```java
SecretRef key = SecretRef.of(EnvSecretStore.system(), "XAI_API_KEY");
LLMConfig voiceConfig = LLMConfig.builder().apiKey(key).build();

ReActAgent agent = ReActAgent.builder()
        .llmClient(client)
        .ttsProvider(OpenAiTextToSpeechProvider.xai(voiceConfig))
        .ttsVoice("eve")                      // not set: the provider's default voice
        .sttProvider(OpenAiTranscriptionProvider.xai(voiceConfig))
        .build();

String question = agent.listen(new File("question.mp3"));
String answer = agent.run(question).getFinalAnswer();
byte[] mp3 = agent.speak(answer);              // the audio, to save, stream or send
```

The builder settings for speech:

| Setting | What it does | Not set |
|---|---|---|
| `ttsProvider` / `sttProvider` | The voice and the ears | `speak` / `listen` throw `IllegalStateException` |
| `ttsVoice` | The voice, as the vendor names it (`anushka`, `alloy`, `eve`) | The provider's default |
| `ttsModel` | The speech model (`bulbul:v3`, `gpt-4o-mini-tts`) | The provider's default |
| `ttsLanguage` | The language to speak, by name or code (`Hindi`, `hi-IN`) | The provider's default |
| `autoPlayAudio` | Also play each spoken answer on this machine's speakers | Off |
| `audioPlayer` | What plays it | A `JavaAudioPlayer`, made on first play |

## Playing the audio

`speak` returns the audio and plays nothing, which is what a server wants. To hear it on the machine running the agent, turn on `autoPlayAudio(true)`. The default player, `JavaAudioPlayer`, uses Java Sound, which plays WAV, AIFF and AU but not MP3: it skips MP3 with one warning that says so. For OpenAI or xAI on a desktop, pass an `AudioPlayer` of your own that can play MP3, or play the bytes `speak` returns in a browser. Nothing is written to disk.

## Using a provider directly

The providers work without an agent:

```java
TextToSpeechProvider openAiVoice = OpenAiTextToSpeechProvider.openai(
        LLMConfig.builder().apiKey(SecretRef.of(EnvSecretStore.system(), "OPENAI_API_KEY")).build());
TextToSpeechResponse spoken = openAiVoice.generateSpeech(TextToSpeechRequest.builder()
        .text("Hello!").speaker("nova").pace(1.1).build());

SpeechToTextProvider ears = OpenAiTranscriptionProvider.openai(
        LLMConfig.builder().apiKey(SecretRef.of(EnvSecretStore.system(), "OPENAI_API_KEY")).build());
TranscriptionResponse heard = ears.transcribe(new File("namaste.m4a"), TranscriptionRequest.builder()
        .translateToEnglish(true).build());     // OpenAI only
```

What each vendor does with a request:

| Request field | OpenAI | xAI |
|---|---|---|
| speaker (voice) | `voice`, default `alloy` | `voice_id`, default `eve` |
| model | `model`, default `gpt-4o-mini-tts` (speech) or `gpt-4o-mini-transcribe` (hearing) | Ignored for speech; sent for hearing only when set |
| language | Ignored for speech (it speaks the text's language); a hint for hearing | Sent, as the language alone (`hi-IN` becomes `hi`) |
| pace | `speed` | Ignored |
| translate to English | Uses `/v1/audio/translations` with `whisper-1` | Refused: transcribe, then translate the text |
| timestamps | Refused | Refused |

An option a vendor cannot honour is refused with an `IllegalArgumentException`, not silently dropped.

## Keys

Each provider resolves its key for its own host on every request (`api.openai.com`, `api.x.ai`), so a key [bound to hosts in the secret store](Secret-Store.md) is never sent anywhere else, and no key is kept in a field. Errors name the secret, never its value.

## In a Loom script

A Loom agent's `voice { listen speak language voice out }` block uses Sarvam today; see [Memory, Voice and Languages](../../loom/ai-agent4j-loom/LOOM_GUIDE.md#memory-voice-and-languages) in the Loom guide.
