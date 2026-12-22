"""
Компактный FastAPI-сервер Qwen3-TTS для «Фолианта» (Windows / Linux, RTX 3050 8 ГБ).

Особенности:
- Строго ОДНА модель в VRAM одновременно (автовыгрузка + очистка кэша CUDA).
- Управление загрузкой/выгрузкой моделей и телеметрия GPU для телефона.
- Студия VoiceDesign: создание эталонного WAV по описанию и сохранение в voices/.
- Кэш voice_clone_prompt для стабильного одинакового голоса на протяжении всей книги.
- OpenAI-совместимый POST /v1/audio/speech (WAV).
- Опциональная защита Bearer-ключом через переменную окружения FOLIANT_API_KEY.
"""

from __future__ import annotations

import gc
import io
import json
import os
import re
import threading
import time
from pathlib import Path
from typing import Any, Optional

import soundfile as sf
import torch
from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.responses import FileResponse, Response
from pydantic import BaseModel, Field

try:
    from qwen_tts import Qwen3TTSModel
except ImportError as exc:
    raise RuntimeError(
        "Не установлен пакет qwen-tts. Выполните: pip install -r requirements.txt"
    ) from exc


BASE_DIR = Path(__file__).resolve().parent
VOICES_DIR = BASE_DIR / "voices"
VOICES_DIR.mkdir(parents=True, exist_ok=True)

API_KEY = os.environ.get("FOLIANT_API_KEY", "").strip()
DEFAULT_BASE_MODEL = os.environ.get("FOLIANT_DEFAULT_BASE_MODEL", "base_1.7b").strip()
ATTN_IMPL = os.environ.get("FOLIANT_ATTN_IMPL", "sdpa").strip()

MODELS: dict[str, dict[str, str]] = {
    "base_1.7b": {
        "repo": "Qwen/Qwen3-TTS-12Hz-1.7B-Base",
        "label": "Base 1.7B",
        "hint": "Лучшее качество озвучки глав по эталону",
        "vram_estimate": "~5–6 ГБ",
        "kind": "base",
    },
    "base_0.6b": {
        "repo": "Qwen/Qwen3-TTS-12Hz-0.6B-Base",
        "label": "Base 0.6B",
        "hint": "Быстрее, с запасом памяти для RTX 3050",
        "vram_estimate": "~3–4 ГБ",
        "kind": "base",
    },
    "voicedesign_1.7b": {
        "repo": "Qwen/Qwen3-TTS-12Hz-1.7B-VoiceDesign",
        "label": "VoiceDesign 1.7B",
        "hint": "Создание нового голоса по описанию",
        "vram_estimate": "~5–6 ГБ",
        "kind": "voice_design",
    },
}

SAFE_ID_RE = re.compile(r"[^a-z0-9_-]+")


def sanitize_voice_id(raw: str) -> str:
    cleaned = SAFE_ID_RE.sub("_", raw.strip().lower()).strip("_")[:48]
    if not cleaned:
        raise HTTPException(status_code=400, detail="Некорректный ID голоса (нужна латиница/цифры).")
    return cleaned


def verify_auth(authorization: Optional[str] = Header(default=None)) -> None:
    if not API_KEY:
        return
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Требуется Bearer API ключ.")
    token = authorization.removeprefix("Bearer ").strip()
    if token != API_KEY:
        raise HTTPException(status_code=403, detail="Неверный API ключ.")


class ModelManager:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.active_model_id: str = "none"
        self.busy_state: str = "idle"  # idle | loading | generating
        self.model: Any = None
        self.clone_prompt_cache: dict[tuple[str, str], Any] = {}

    def _cuda_info(self) -> tuple[str, int, int]:
        if not torch.cuda.is_available():
            return ("CPU", 0, 0)
        try:
            props = torch.cuda.get_device_properties(0)
            total_mb = int(props.total_memory // (1024 * 1024))
            free_bytes, total_bytes = torch.cuda.mem_get_info(0)
            used_mb = int((total_bytes - free_bytes) // (1024 * 1024))
            return (props.name, max(used_mb, 0), max(total_mb, 0))
        except Exception:
            return ("CUDA GPU", 0, 0)

    def status(self, message: str = "") -> dict[str, Any]:
        gpu_name, used_mb, total_mb = self._cuda_info()
        return {
            "active_model": self.active_model_id,
            "busy_state": self.busy_state,
            "gpu_name": gpu_name,
            "vram_used_mb": used_mb,
            "vram_total_mb": total_mb,
            "available_models": [
                {
                    "id": mid,
                    "label": meta["label"],
                    "hint": meta["hint"],
                    "vram_estimate": meta["vram_estimate"],
                    "kind": meta["kind"],
                }
                for mid, meta in MODELS.items()
            ],
            "message": message,
        }

    def _unload_locked(self) -> None:
        self.clone_prompt_cache.clear()
        if self.model is not None:
            del self.model
            self.model = None
        self.active_model_id = "none"
        gc.collect()
        if torch.cuda.is_available():
            torch.cuda.empty_cache()
            torch.cuda.ipc_collect()

    def unload(self) -> dict[str, Any]:
        with self._lock:
            self.busy_state = "loading"
            try:
                self._unload_locked()
            finally:
                self.busy_state = "idle"
        return self.status("Модель выгружена, VRAM освобождена.")

    def ensure_loaded(self, model_id: str) -> Any:
        if model_id not in MODELS:
            raise HTTPException(
                status_code=400,
                detail=f"Неизвестная модель «{model_id}». Доступны: {', '.join(MODELS.keys())}.",
            )
        with self._lock:
            if self.active_model_id == model_id and self.model is not None:
                return self.model
            self.busy_state = "loading"
            try:
                self._unload_locked()
                repo = MODELS[model_id]["repo"]
                device = "cuda:0" if torch.cuda.is_available() else "cpu"
                dtype = torch.bfloat16 if (torch.cuda.is_available() and torch.cuda.is_bf16_supported()) else torch.float16
                if device == "cpu":
                    dtype = torch.float32
                kwargs: dict[str, Any] = {
                    "device_map": device,
                    "dtype": dtype,
                }
                if device.startswith("cuda") and ATTN_IMPL:
                    kwargs["attn_implementation"] = ATTN_IMPL
                try:
                    loaded = Qwen3TTSModel.from_pretrained(repo, **kwargs)
                except Exception:
                    kwargs.pop("attn_implementation", None)
                    loaded = Qwen3TTSModel.from_pretrained(repo, **kwargs)
                self.model = loaded
                self.active_model_id = model_id
                return loaded
            except Exception as exc:
                self._unload_locked()
                raise HTTPException(status_code=500, detail=f"Ошибка загрузки {model_id}: {exc}") from exc
            finally:
                self.busy_state = "idle"


manager = ModelManager()
app = FastAPI(title="Foliant Qwen3-TTS Companion", version="1.0.0")


def voice_meta_path(voice_id: str) -> Path:
    return VOICES_DIR / f"{voice_id}.json"


def voice_wav_path(voice_id: str) -> Path:
    return VOICES_DIR / f"{voice_id}.wav"


def load_voice_meta(voice_id: str) -> Optional[dict[str, Any]]:
    meta_file = voice_meta_path(voice_id)
    if not meta_file.exists():
        return None
    data = json.loads(meta_file.read_text(encoding="utf-8"))
    data["has_sample"] = voice_wav_path(voice_id).exists()
    return data


def list_all_voices() -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    for meta_file in sorted(VOICES_DIR.glob("*.json")):
        try:
            data = json.loads(meta_file.read_text(encoding="utf-8"))
            vid = data.get("voice_id") or meta_file.stem
            data["voice_id"] = vid
            data["has_sample"] = voice_wav_path(vid).exists()
            result.append(data)
        except Exception:
            continue
    return result


class ModelLoadRequest(BaseModel):
    model: str


class VoiceDesignPayload(BaseModel):
    voice_id: str
    display_name: str = ""
    instruct: str = Field(..., min_length=3)
    language: str = "Russian"
    ref_text: str = Field(..., min_length=3)
    x_vector_only: bool = False
    overwrite: bool = True


class SpeechRequest(BaseModel):
    model: str = DEFAULT_BASE_MODEL
    input: str = Field(..., min_length=1)
    voice: str = ""
    response_format: str = "wav"
    instructions: Optional[str] = None


@app.get("/health")
def health() -> dict[str, Any]:
    return {"ok": True, "active_model": manager.active_model_id}


@app.get("/v1/models/status", dependencies=[Depends(verify_auth)])
def models_status() -> dict[str, Any]:
    return manager.status()


@app.post("/v1/models/load", dependencies=[Depends(verify_auth)])
def models_load(req: ModelLoadRequest) -> dict[str, Any]:
    model_id = req.model.strip()
    manager.ensure_loaded(model_id)
    return manager.status(f"Загружена модель {model_id}.")


@app.post("/v1/models/unload", dependencies=[Depends(verify_auth)])
def models_unload() -> dict[str, Any]:
    return manager.unload()


@app.get("/v1/audio/voices", dependencies=[Depends(verify_auth)])
def get_voices() -> dict[str, Any]:
    return {"voices": list_all_voices()}


@app.post("/v1/audio/voices/design", dependencies=[Depends(verify_auth)])
def design_voice(payload: VoiceDesignPayload) -> dict[str, Any]:
    vid = sanitize_voice_id(payload.voice_id)
    if not payload.overwrite and voice_meta_path(vid).exists():
        raise HTTPException(status_code=409, detail=f"Профиль «{vid}» уже существует.")

    design_model = manager.ensure_loaded("voicedesign_1.7b")
    with manager._lock:
        manager.busy_state = "generating"
        try:
            lang = None if payload.language.strip().lower() == "auto" else payload.language.strip()
            wavs, sr = design_model.generate_voice_design(
                text=payload.ref_text.strip(),
                language=lang or "Russian",
                instruct=payload.instruct.strip(),
            )
            wav = wavs[0]
            wav_file = voice_wav_path(vid)
            sf.write(str(wav_file), wav, sr)
            duration_sec = float(len(wav)) / float(sr) if sr else 0.0

            meta = {
                "voice_id": vid,
                "display_name": payload.display_name.strip() or vid,
                "instruct": payload.instruct.strip(),
                "language": payload.language.strip() or "Russian",
                "ref_text": payload.ref_text.strip(),
                "x_vector_only": bool(payload.x_vector_only),
                "duration_sec": round(duration_sec, 2),
                "sample_rate": int(sr),
                "created_at": int(time.time()),
                "has_sample": True,
            }
            voice_meta_path(vid).write_text(
                json.dumps(meta, ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
            # Invalidate cached clone prompts for this voice ID
            for key in list(manager.clone_prompt_cache.keys()):
                if key[1] == vid:
                    manager.clone_prompt_cache.pop(key, None)
            return {"voice": meta}
        except Exception as exc:
            raise HTTPException(status_code=500, detail=f"Ошибка VoiceDesign: {exc}") from exc
        finally:
            manager.busy_state = "idle"


@app.get("/v1/audio/voices/{voice_id}/sample", dependencies=[Depends(verify_auth)])
def get_voice_sample(voice_id: str) -> FileResponse:
    vid = sanitize_voice_id(voice_id)
    wav_file = voice_wav_path(vid)
    if not wav_file.exists():
        raise HTTPException(status_code=404, detail=f"Образец голоса «{vid}» не найден.")
    return FileResponse(path=str(wav_file), media_type="audio/wav", filename=f"{vid}.wav")


@app.delete("/v1/audio/voices/{voice_id}", dependencies=[Depends(verify_auth)])
def delete_voice(voice_id: str) -> dict[str, Any]:
    vid = sanitize_voice_id(voice_id)
    meta_file = voice_meta_path(vid)
    wav_file = voice_wav_path(vid)
    if not meta_file.exists() and not wav_file.exists():
        raise HTTPException(status_code=404, detail=f"Профиль «{vid}» не найден.")
    if meta_file.exists():
        meta_file.unlink()
    if wav_file.exists():
        wav_file.unlink()
    for key in list(manager.clone_prompt_cache.keys()):
        if key[1] == vid:
            manager.clone_prompt_cache.pop(key, None)
    return {"deleted": vid}


@app.post("/v1/audio/speech", dependencies=[Depends(verify_auth)])
def audio_speech(req: SpeechRequest) -> Response:
    text = req.input.strip()
    if not text:
        raise HTTPException(status_code=400, detail="Пустой текст для озвучки.")

    requested_model = req.model.strip()
    if requested_model in ("base_1.7b", "base_0.6b"):
        model_id = requested_model
    else:
        model_id = DEFAULT_BASE_MODEL if DEFAULT_BASE_MODEL in ("base_1.7b", "base_0.6b") else "base_1.7b"

    voices = list_all_voices()
    voice_id = req.voice.strip()
    if voice_id:
        voice_id = sanitize_voice_id(voice_id)
        meta = load_voice_meta(voice_id)
        if meta is None or not voice_wav_path(voice_id).exists():
            raise HTTPException(
                status_code=404,
                detail=f"Голосовой профиль «{voice_id}» не найден. Создайте его через VoiceDesign в приложении.",
            )
    elif voices:
        meta = voices[0]
        voice_id = meta["voice_id"]
    else:
        raise HTTPException(
            status_code=400,
            detail="На сервере пока нет ни одного голосового профиля. Нажмите «Создать голос (VoiceDesign)» в «Фолианте».",
        )

    base_model = manager.ensure_loaded(model_id)
    with manager._lock:
        manager.busy_state = "generating"
        try:
            cache_key = (model_id, voice_id)
            prompt = manager.clone_prompt_cache.get(cache_key)
            if prompt is None:
                wav_path = str(voice_wav_path(voice_id))
                ref_text = meta.get("ref_text", "")
                x_vec = bool(meta.get("x_vector_only", False))
                prompt = base_model.create_voice_clone_prompt(
                    ref_audio=wav_path,
                    ref_text=None if x_vec else ref_text,
                    x_vector_only_mode=x_vec,
                )
                manager.clone_prompt_cache[cache_key] = prompt

            lang = meta.get("language", "Russian")
            if not lang or lang.lower() == "auto":
                lang = "Russian"

            wavs, sr = base_model.generate_voice_clone(
                text=text,
                language=lang,
                voice_clone_prompt=prompt,
            )
            buf = io.BytesIO()
            sf.write(buf, wavs[0], sr, format="WAV", subtype="PCM_16")
            return Response(content=buf.getvalue(), media_type="audio/wav")
        except Exception as exc:
            raise HTTPException(status_code=500, detail=f"Ошибка синтеза речи: {exc}") from exc
        finally:
            manager.busy_state = "idle"
