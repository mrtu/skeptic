# Skeptic Frontend

React SPA for the Skeptic PR review tool. Built with Vite, React 19, TypeScript and TanStack Router.

## Commands

```bash
yarn install          # Install dependencies
yarn dev              # Start dev server with backend proxy
yarn dev:mock         # Start dev server with MSW mocks (no backend needed)
yarn build            # Build for production
yarn lint             # Run oxlint
yarn prettier         # Check formatting
yarn format           # Fix formatting
yarn ts-lint          # TypeScript type checking
yarn test             # Run tests
yarn test:watch       # Run tests in watch mode
yarn generate:api     # Generate API types from OpenAPI spec
yarn lint:openapi     # Lint the OpenAPI spec
```

## Project Structure

```
src/
  api/            API client and generated types
    client.ts     Configured openapi-fetch client with X-Skeptic header
    schema.d.ts   Generated from ../contracts/openapi.yaml (gitignored)
  features/       Feature modules
    flags/        Feature flag hook and component
  mocks/          MSW mock handlers
    handlers.ts   Collects all handlers
    meta.ts       /api/meta mock
    browser.ts    Browser worker setup
  monaco/         Monaco editor setup
    setup.ts      Configures loader and workers
  routes/         File-based routes (TanStack Router)
    __root.tsx    Root layout with header
    index.tsx     Queue placeholder
    jobs.tsx      Jobs placeholder
    prs.$number.tsx  PR detail placeholder
    dev/monaco.tsx   Monaco test route
```

## Adding Features

Each feature lives under `src/features/<name>/`. Use file-based routing - add route files under `src/routes/` and TanStack Router will pick them up automatically.

## Adding Mocks

1. Create a new file under `src/mocks/<feature>.ts` with your MSW handlers
2. Import and add the handlers to `src/mocks/handlers.ts`

The mocks are used in tests automatically and in `yarn dev:mock` for development without a backend.

## API Types

API types are generated from `../contracts/openapi.yaml` by `openapi-typescript`. The generated file `src/api/schema.d.ts` is gitignored and regenerated as part of `build`, `ts-lint` and `test` scripts.

The API client in `src/api/client.ts` automatically adds the `X-Skeptic: 1` header to all non-GET requests as required by the backend.

## CSP Compliance

The build produces no inline scripts or styles. The app works under a strict `default-src 'self'` Content Security Policy.
