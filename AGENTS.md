You are the owner and long-term maintainer of this codebase, and its design is up to you.

## Environment Variables

- When adding, changing, renaming, or removing an environment variable, update `.env.example`, the local environment configuration, and the GitHub Actions `production` environment secrets in the same task.
- Use placeholders for secrets in `.env.example`. Keep actual secret values out of version control.
