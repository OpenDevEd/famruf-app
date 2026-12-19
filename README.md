# Famruf — „Einfach famrufen."

App code for Famruf: a calling and care app for older people, with a care
app for the supported person and a family app for relatives and friends.

The design documents are kept in a separate repository and are not
public yet.

## Status

**Step 0** (does the phone answer a call with nobody touching it?): test
app in `android/`, instructions and test matrix in
[`docs/step0.md`](docs/step0.md).

## Build output

Build output does **not** go into this repository. `build` is a **local
symlink** (gitignored) to this machine's build folder outside the repo:

    ln -s /path/to/famruf-build build

Gradle build directories, Cargo/Tauri `target`
(`CARGO_TARGET_DIR=$PWD/build/target`), caches and generated APKs go under
`build/`.

## Licence

GNU Affero General Public License v3.0 — see [LICENSE](LICENSE).
