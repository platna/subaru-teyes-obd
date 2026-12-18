import asyncio
import os
import sys
import edge_tts

RAW_DIR = os.path.join("app", "src", "main", "res", "raw")
os.makedirs(RAW_DIR, exist_ok=True)

PHRASES = {
    "test": "Субару Аутбек. Система контроля температуры активна.",
    "coolant": "Внимание! Перегрев двигателя. Проверьте температуру охлаждающей жидкости.",
    "cvt": "Внимание! Перегрев вариатора. Снизьте нагрузку.",
    "both": "Внимание! Перегрев двигателя и вариатора. Срочно снизьте нагрузку и остановитесь.",
    "low_volt": "Внимание! Низкое напряжение бортсети. Проверьте генератор.",
    "high_volt": "Внимание! Перезаряд аккумулятора. Проверьте генератор.",
}

VOICES = {
    "f": "ru-RU-SvetlanaNeural",
    "m": "ru-RU-DmitryNeural",
}


async def synth_one(voice_id: str, text: str, out_path: str):
    last_err = None
    for attempt in range(1, 5):
        try:
            comm = edge_tts.Communicate(text=text, voice=voice_id, rate="+2%")
            await comm.save(out_path)
            size = os.path.getsize(out_path)
            if size > 2000:
                return size
            raise RuntimeError(f"Generated file too small: {size} bytes")
        except Exception as e:
            last_err = e
            print(f"Retry {attempt}/4 for {os.path.basename(out_path)}: {e}", flush=True)
            await asyncio.sleep(1.5 * attempt)
    raise RuntimeError(f"Failed to synthesize {out_path}: {last_err}")


async def main():
    total = 0
    for prefix, voice_id in VOICES.items():
        for key, text in PHRASES.items():
            filename = f"voice_{prefix}_{key}.mp3"
            out_path = os.path.join(RAW_DIR, filename)
            size = await synth_one(voice_id, text, out_path)
            total += size
            print(f"OK {filename} ({size // 1024} KB)", flush=True)
    print(f"ALL 12 NEURAL VOICE CLIPS READY ({total // 1024} KB total)", flush=True)


if __name__ == "__main__":
    asyncio.run(main())
