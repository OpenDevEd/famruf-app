# famruf-app — notes for Claude

- Design documents: `../README.md`, `../design-plan-d.md`, `../design-plan-c.md`
  (separate notes repo; this directory is gitignored there).
- **Build folder:** `build/` — a gitignored local symlink to the machine's
  build folder outside the repo. All build output, caches and APKs go there,
  never into tracked files. **Never write the folder's actual path into
  committed files.** It is granted read-write in the outer `../.twrw`.
- Remote: `git@github.com:OpenDevEd/famruf-app.git` (GitHub) — do not push
  without asking. Pushing from the sandbox needs `map:github` (or `map:ssh`), granted in `../.twrw`.
- **No `.twrw` in this repo.** Sandbox grants (build folder, `map:github`) live
  only in the outer `../.twrw`; launch sessions from `../` or rely on it there.
- **Android build:** `cd android && GRADLE_USER_HOME=$PWD/../build/gradle-home ./gradlew :app:assembleDebug`
  (`~/.gradle` itself is read-only in the sandbox). APK under
  `build/android/app/outputs/apk/debug/`. Step 0: `docs/step0.md`.
- **Secrets:** `secrets/` is a gitignored symlink to the private notes repo's
  `secrets/`. The debug build embeds them (step 0 only); never commit,
  print or distribute them.
