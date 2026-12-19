# 로컬 모델 설치기

이 폴더는 로컬 작업실의 모델 설치와 저장공간 검사를 담당한다. Python 3.11 이상과 Linux 또는 WSL을 사용한다. 기존 모델을 다른 이름으로 바꾸거나 지우지 않는다. 일반 서비스와 유료 영상 생성은 이 설치기를 사용하지 않는다.

## 실행본 구성

1. 전용 폴더에 `worker.py`, `storage.py`, `catalog.py`, `transfer.py`를 복사한다. 프런트엔드의 `tools/device-models.json`과 `tools/onnx_weights.py`, 백엔드의 `tools/motion/wan-files.json`도 같은 곳에 복사한다. 서버와 동일한 릴리스의 파일을 쓴다.
2. API와 웹 서버의 작업 폴더에서 `.hype-models`가 같은 저장소를 가리키게 한다. 실행기 설정은 [Wan 설치 안내](../motion/README.md)의 `hype-wan.json`을 사용한다. 영상 모델은 첫 번째 폴더에만 설치하고 추가 폴더는 읽기만 한다. 실행기 또는 ComfyUI가 없을 때는 브라우저 모델만 설치할 수 있다.
3. 로컬 전용 API에 `--studio.model-store.directory=<전용 폴더의 절대 경로>`를 전달한다. WSL에서는 시작할 때 `python3 -I -B storage.py`로 배포판의 가상 디스크가 있는 Windows 드라이브 문자를 읽고 `--studio.model-store.drive=<문자>`로 전달한다. 배포판의 여유 공간과 Windows 드라이브 여유 공간 중 작은 값을 쓴다. 실제 저장소를 확인하지 못하면 설치를 보류한다.

목록 조회 시 파일 존재 여부와 크기를 확인한다. 설치를 시작하면 기존 공통 파일과 새 파일의 SHA-256을 확인한다. 모델 버전과 다운로드 주소는 릴리스에 포함된 목록으로 고정한다. 설치 중 파일이 생기거나 충돌하면 덮어쓰지 않고 중단한다. 브라우저에 파일 경로와 다운로드 주소를 보낼 필요가 없다.

설치 중 최대 필요량에 1GiB를 더한 공간이 없으면 진행할 수 없다. 예상 잔여 공간이 10GiB 미만이면 확인을 한 번 더 받는다. 여유 공간은 작업 시작 직전과 다운로드 중에도 다시 확인한다.

오프라인 시험은 백엔드 폴더에서 `python3 -B tools/model_store/test_store.py`로 실행한다.
