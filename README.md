# Magrathea Registry

A package-manager-agnostic artifact registry built with **Spring Reactive** and
**Java 21** using a database-free MVP core. Protocol adapters handle Maven,
OCI/Registry V2, and signed **Pacman 7.1** release publication.

> **Status:** MVP in active development. Hosted Maven releases and core Pacman
> 7.1 publication are implemented; Maven SNAPSHOT remains `@not-implemented` and
> hosted OCI remains `@partial`. Previous detailed notes are preserved in
> [docs/arc42/legacy-readme-status.md](docs/arc42/legacy-readme-status.md).

## Features

- **Immutable CAS blobstore** with conditional atomic release pointer switches.
- **Server-managed Pacman 7.1 publication** with `.PKGINFO` inspection, default signing, and `repo-add`.
- **Streamed hosted uploads** and bounded manifest processing.
- **Honest BDD qualification** across Cucumber feature suites and native probes.

## Quick Start

```sh
./mvnw verify
```

## Documentation

- **[User Manual](docs/usermanual/index.adoc)** — usage workflows and troubleshooting (captures tracked in `docs/usermanual/images/`).
- **[Architecture (arc42)](docs/arc42/arc42-template.adoc)** — modular AsciiDoc architecture documentation, ADRs, quality requirements, risks, glossary, and appendices (requirements and compatibility matrix).

## License

No top-level `LICENSE` file has been published in this repository yet.
