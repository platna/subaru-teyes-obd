import os
import struct
import subprocess
import wave
import torch

RAW_DIR = os.path.join("app", "src", "main", "res", "raw")
os.makedirs(RAW_DIR, exist_ok=True)

MODEL_URL = "https://models.silero.ai/models/tts/ru/v4_ru.pt"
MODEL_FILE = "/tmp/silero_v4_ru.pt"
SAMPLE_RATE = 48000

# Знак '+' перед гласной в Silero v4 задаёт точное русское ударение
PHRASES = {
    "test": "Суб+ару Аутб+эк. Сист+ема контр+оля температ+уры акт+ивна.",
    "coolant": "Вним+ание! Перегр+ев дв+игателя. Пров+ерьте температ+уру охлажд+ающей ж+идкости.",
    "cvt": "Вним+ание! Перегр+ев вари+атора. Сн+изьте нагр+узку.",
    "both": "Вним+ание! Перегр+ев дв+игателя и вари+атора. Ср+очно сн+изьте нагр+узку и останов+итесь.",
    "low_volt": "Вним+ание! Н+изкое напряж+ение бортсет+и. Пров+ерьте генер+атор.",
    "high_volt": "Вним+ание! Перезар+яд аккумул+ятора. Пров+ерьте генер+атор.",
}

VOICES = {
    "f": "kseniya",
    "m": "eugene",
}


def save_pcm16_wav(tensor, wav_path: str):
    samples = tensor.clamp(-1.0, 1.0).mul(32767.0).to(torch.int16).cpu().tolist()
    with wave.open(wav_path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(struct.pack(f"<{len(samples)}h", *samples))


def main():
    device = torch.device("cpu")
    torch.set_num_threads(4)

    if not os.path.isfile(MODEL_FILE):
        print("Downloading Silero v4 RU neural TTS model...", flush=True)
        torch.hub.download_url_to_file(MODEL_URL, MODEL_FILE)

    model = torch.package.PackageImporter(MODEL_FILE).load_pickle("tts_models", "model")
    model.to(device)

    total = 0
    for prefix, speaker in VOICES.items():
        for key, text in PHRASES.items():
            wav_path = f"/tmp/voice_{prefix}_{key}.wav"
            mp3_name = f"voice_{prefix}_{key}.mp3"
            mp3_path = os.path.join(RAW_DIR, mp3_name)

            audio = model.apply_tts(
                text=text,
                speaker=speaker,
                sample_rate=SAMPLE_RATE,
                put_accent=True,
                put_yo=True,
            )
            save_pcm16_wav(audio, wav_path)

            subprocess.run(
                [
                    "ffmpeg",
                    "-y",
                    "-loglevel",
                    "error",
                    "-i",
                    wav_path,
                    "-af",
                    "loudnorm=I=-16:TP=-1.5:LRA=11",
                    "-b:a",
                    "64k",
                    mp3_path,
                ],
                check=True,
            )
            os.remove(wav_path)
            size = os.path.getsize(mp3_path)
            total += size
            print(f"OK {mp3_name} ({speaker}, {size // 1024} KB)", flush=True)

    print(f"ALL 12 SILERO NEURAL VOICE CLIPS READY ({total // 1024} KB total)", flush=True)


if __name__ == "__main__":
    main()
