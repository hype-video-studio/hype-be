You are the owner and long-term maintainer of this codebase, and its design is up to you.

## Environment Variables

- When adding, changing, renaming, or removing an environment variable, update `.env.example`, the local environment configuration, and the GitHub Actions `production` environment secrets in the same task.
- Use placeholders for secrets in `.env.example`. Keep actual secret values out of version control.

## Server Restarts

- 서버는 사용자가 명시적으로 요청한 경우에만 재시작한다.

## 디렉토리 컨벤션 
- 백앤드 디렉토리는 도메인형 구조 (Domain-Driven Design, DDD) 로 해주세요. 도메인 별 Controller , service, repository, domain, dto 를 만들어 논리적으로 분리하세요.