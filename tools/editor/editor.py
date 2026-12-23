"""Offline Hype media worker. Input comes from the owned project, never a command string."""
import io
import json
from pathlib import Path
import re
import subprocess
import sys
import wave

MODELS = (Path("/opt/hype-editor") if Path("/opt/hype-editor").is_dir() else Path.home() / ".local/share/hype-video-studio/runtime/editor") / "models"
SAMPLES_PER_FRAME = 2000


def language(text):
    if re.search(r"[가-힣]", text):
        return "ko"
    if re.search(r"[\u3040-\u30ff]", text):
        return "ja"
    if re.search(r"[\u4e00-\u9fff]", text):
        return "zh"
    return "en"


def speech(lines, voice):
    import soundfile
    from supertonic import TTS
    tts = TTS(model_dir=MODELS / "supertonic-3", auto_download=False,
              intra_op_num_threads=3, inter_op_num_threads=1)
    style = tts.get_voice_style(voice)
    for line in lines:
        lang = language(line["text"])
        if lang not in {"ko", "en", "ja"}:
            Path("language").touch()
            raise ValueError("Unsupported voice language")
        data, _ = tts.synthesize(line["text"], voice_style=style, lang=lang, total_steps=6)
        buf = io.BytesIO()
        soundfile.write(buf, data.reshape(-1), tts.sample_rate, format="WAV", subtype="PCM_16")
        yield buf.getvalue()


def pcm(data, filters):
    return subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-i", "pipe:0", "-af", filters,
                           "-ar", "48000", "-ac", "1", "-f", "s16le", "pipe:1"], input=data,
                          stdout=subprocess.PIPE, check=True, timeout=10).stdout


def narrate(lines, voice):
    # One clock-aligned asset leaves the music track available for the score.
    wavs = speech(lines, voice)
    duration = lines[-1]["end"] - lines[0]["start"]
    audio = bytearray(2 * duration * SAMPLES_PER_FRAME)
    for item, wav in zip(lines, wavs, strict=True):
        at = (item["start"] - lines[0]["start"]) * SAMPLES_PER_FRAME * 2
        length = (item["end"] - item["start"]) * SAMPLES_PER_FRAME * 2
        clean = "silenceremove=start_periods=1:start_threshold=-55dB,areverse,silenceremove=start_periods=1:start_threshold=-55dB,areverse"
        samples = pcm(wav, clean)
        if len(samples) > length * 2.2:
            Path("too-long").touch()
            raise ValueError("Narration will not fit")
        if len(samples) > length:
            samples = pcm(wav, clean + ",atempo=" + str(len(samples) / length * 1.04))
        if len(samples) < 100 or len(samples) > length:
            raise ValueError("Invalid synthesized speech")
        audio[at:at + len(samples)] = samples
    with wave.open("narration.wav", "wb") as dest:
        dest.setparams((1, 2, 48000, 0, "NONE", ""))
        dest.writeframes(audio)


def faces(source, ranges):
    import cv2 as cv
    cv.setNumThreads(3)
    reader = cv.VideoCapture(source)
    width = int(reader.get(cv.CAP_PROP_FRAME_WIDTH))
    height = int(reader.get(cv.CAP_PROP_FRAME_HEIGHT))
    if width < 1 or height < 1 or width * height > 3840 * 2160:
        raise ValueError("Invalid video dimensions")
    scaled = min(1.0, 960 / max(height, width))
    size = (int(width * scaled), int(height * scaled))
    detector = cv.FaceDetectorYN.create(str(MODELS / "yunet.onnx"), "", size, 0.65, 0.3, 250)
    active = {f for start, end in ranges for f in range(start, end)}
    cmd = ["ffmpeg", "-v", "error", "-nostdin", "-f", "rawvideo", "-s", f"{width}x{height}",
           "-pix_fmt", "bgr24", "-r", "24", "-i", "pipe:0", "-i", source, "-map", "0:v",
           "-map", "1:a:0?", "-c:a", "copy", "-c:v", "libx264", "-threads", "3",
           "-pix_fmt", "yuv420p", "-preset", "veryfast", "-crf", "15", "-bf", "0",
           "-video_track_timescale", "12288", "redacted.mp4"]
    detected = set()
    recent = []
    with subprocess.Popen(cmd, stdin=subprocess.PIPE) as writer:
        for frame_index in range(720):
            success, frame = reader.read()
            if not success:
                raise ValueError("Incomplete source movie")
            if frame_index in active:
                small = cv.resize(frame, size, interpolation=cv.INTER_AREA)
                _, boxes = detector.detect(small)
                current = []
                if boxes is not None:
                    detected.add(frame_index)
                    for x, y, w, h in boxes[:, :4] / scaled:
                        current.append((max(0, int(x - w * .35)), max(0, int(y - h * .45)),
                                        min(width, int(x + w * 1.35)), min(height, int(y + h * 1.3))))
                recent = [current] + recent[:3]
                for group in recent:
                    for x, y, end_x, end_y in group:
                        if x >= end_x or y >= end_y:
                            continue
                        part = frame[y:end_y, x:end_x]
                        pixels = cv.resize(part, (6, 6), interpolation=cv.INTER_AREA)
                        part[:] = cv.resize(pixels, (end_x - x, end_y - y), interpolation=cv.INTER_NEAREST)
            else:
                recent = []
            writer.stdin.write(frame.tobytes())
        writer.stdin.close()
        if writer.wait(timeout=30):
            raise ValueError("Encoding failed")
    reader.release()
    if not detected:
        Path("no-faces").touch()
        raise ValueError("No faces detected")


if __name__ == "__main__":
    request = json.loads(Path("request.json").read_text(encoding="utf-8"))
    task = sys.argv[1]
    if task == "narrate":
        narrate(request["lines"], request.get("voice", "F1"))
    elif task == "faces":
        faces(sys.argv[2], request["ranges"])
    else:
        raise ValueError("Unknown task")
