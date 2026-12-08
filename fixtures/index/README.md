# Index fixtures

Synthetic inputs for the `index` module's tests. Nothing here comes from netspring.

- `maven_install.json` - the rules_jvm_external lock file shape, with a jar the cache holds (`alpha`), one it doesn't (`beta`), a pom-only artefact (`bom`), a sha256 that tries to escape the cache directory (`escape`), unsafe characters in a name and version (`odd`), and two artefacts sharing a jar. `ClasspathBuilderTest` builds a fake Bazel cache for it at run time.
