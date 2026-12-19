# 로컬 영상 모델 준비

이 모듈은 각 PC에서 Hype 서버를 실행하는 구성을 대상으로 한다. `WanVideoModel`이 같은 PC의 Python 프로세스에서 이미지 한 장을 짧은 영상으로 만든다. 외부 영상 키가 필요 없다. 원격 서버에 설치하면 서버의 GPU를 보게 되므로 각 사용자 PC에서 로컬 작업실을 실행한다. 브라우저의 WebGPU를 쓰는 입체 효과, 자막, 문장 추천은 별도로 동작한다.

## 모델 선택

화면에서 **내 PC AI 모델**을 열면 동작 생성에 추천하는 Wan 모델과 현재 실행할 수 없는 이유를 확인할 수 있다. 설치된 모델 목록은 파일과 실행기를 확인한 결과다. GPU가 바쁘거나 메모리가 부족해도 설치된 모델은 목록에 남는다. **영상 대본 → AI 영상 만들기 → 내 PC · 무료 → AI 동작 생성**에서는 지금 실행 가능한 모델만 고를 수 있다. 실행 직전에도 메모리를 다시 검사한다.

|모드|생성 크기와 프레임|사용 조건|
|---|---|---|
|기본|Wan 2.1 Fun 1.3B · 288×512 · 49장|NVIDIA GPU 7,400MiB 이상, 시스템 14,200MiB 이상. 여유 VRAM 5,500MiB 이상, 여유 RAM 4,650MiB 이상|
|정밀|같은 모델 · 384×672 · 65장|여유 VRAM 8,700MiB 초과, RAM 6,200MiB 초과|
|고화질|Wan 2.2 I2V A14B · 480×848 · 81장|고화질 모델 설치, 여유 VRAM 11,200MiB 이상, RAM 15,800MiB 이상|

이 수치는 이 작업실의 보수적인 시작 조건이다. GPU 사용률이 50% 이상이거나, Windows에서 추가로 커밋할 수 있는 메모리가 8,500MiB 미만이면 대기한다. 자동과 빠르게는 가능한 가장 작은 모델을 고르고 고품질은 가능한 가장 큰 모델을 고른다. 실행할 수 없으면 **빠른 입체 효과** 또는 **사진으로 영상 만들기**를 바로 선택할 수 있다. 외부 API로 자동 전환하지 않는다.

## 원본 사진을 활용한 배경 보정

생성 크기는 표의 값과 같다. OpenCV Python 모듈이 있으면 인코딩 전에 원본 사진의 모서리를 추적해 카메라의 작은 이동과 회전을 추정한다. 한 컷 내내 대응하는 위치의 색과 질감이 안정된 곳에만 사진 디테일을 더한다. 움직임이 큰 영역은 생성 결과를 유지한다. 위치가 맞지 않거나 OpenCV가 없으면 이 단계를 건너뛴다.

보정을 적용한 중간 영상은 너비가 480픽셀이다. 대본 길이에 맞춰 동작을 보간하고 세로 HD로 편집한 뒤, 다운로드할 때 세로 FHD를 선택할 수 있다. 생성 단계에서 바뀐 사람의 동작이나 물체의 모양은 확대만으로 복구할 수 없으므로 최종 저장 전 영상을 확인한다.

## 새 PC에 설치

로컬 작업실에 실행기와 ComfyUI, ComfyUI-GGUF를 연결하고 [모델 설치기](../model_store/README.md)를 활성화하면 **내 PC AI 모델 → 모델 설치 및 저장공간 → AI 동작 생성**에서 Wan 모델을 설치할 수 있다. 디스크 여유 공간을 확인하고 필요한 파일만 내려받는다. 이미 설치된 공통 파일은 다른 모델에서도 재사용한다. 아래 명령으로도 설치할 수 있다.

현재 검증한 환경은 Python 3.11, NVIDIA CUDA용 PyTorch 2.6, ComfyUI 0.3.60과 호환되는 ComfyUI-GGUF, PyAV, psutil, NumPy와 Pillow다. 해당 패키지와 ComfyUI 실행 의존성이 설치된 Python을 사용한다. 기본 FFmpeg와 ffprobe는 로컬 Hype 서버에서 실행할 수 있어야 한다. ComfyUI HTTP 서버를 켤 필요가 없다.

아래 명령은 백엔드 폴더에서 실행한다. 첫 명령은 필요한 용량만 보여 준다. `--install`을 붙여야 공개 모델을 내려받는다. 기존 파일은 검증 후 사용하고, 파일이 다르면 덮어쓰지 않고 멈춘다. 기존 모델 루트를 읽기 전용으로 더하려면 `--reuse "/path/to/other/models"`를 추가한다.

```bash
python -B tools/motion/prepare_wan.py .hype-wan/models
python -B tools/motion/prepare_wan.py .hype-wan/models --install
python -B tools/motion/prepare_wan.py .hype-wan/models --check --comfy "/path/to/ComfyUI" --write-config hype-wan.json
python -B -m unittest discover -s tools/motion
```

- 기본 설치는 약 8.8GB다. 고성능 컴퓨터에서 `--bundle cinema`는 큰 모델과 공통 파일만 준비한다. `--bundle all`은 두 모델을 함께 준비한다. 설치와 검사에 같은 옵션을 준다.
- `hype-wan.json`은 서버가 시작할 때만 읽는다. Python과 Java를 같은 운영체제에서 실행할 때 위 설정 생성을 쓸 수 있다. WSL에서 Windows Python을 실행할 때 `binary`와 `work`는 WSL 절대 경로, `script`, `comfy`, `roots`는 Windows 절대 경로를 사용한다. 이 PC의 전용 실행본은 별도의 실행 폴더에 설정을 만든다.
- `--check`는 네트워크 없이 바이트 수와 SHA-256을 모두 검사한다. [Wan 2.1](https://huggingface.co/Comfy-Org/Wan-2.1), [UMT5](https://huggingface.co/city96/umt5-xxl-encoder-gguf), [Wan 2.2 GGUF](https://huggingface.co/QuantStack/Wan2.2-I2V-A14B-GGUF), [동작 가속 어댑터](https://huggingface.co/Comfy-Org/Wan-2.2)의 파일별 출처와 버전은 `wan-files.json`에 있다.
- 첫 실행에서 토크나이저를 작업 폴더에 캐시한다. Python에는 표준 입력으로 이미지와 지시문을 전달한다. 작업마다 한 프로세스를 실행하며, 웹 서버나 음성 합성 서비스를 열지 않는다. 결과 영상에는 입력 사진과 다른 얼굴, 글자, 구조물이 생길 수 있다.
- 실제 생성 검증은 RTX 2080 8GB에서 기본 모드로 진행했다. 정밀과 14B는 파일 무결성 및 가상 사양별 선택 로직을 검사했다. 해당 GPU에서의 실제 생성 시간과 품질은 미측정이다.
