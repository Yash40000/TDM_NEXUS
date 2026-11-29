# Download Nexus and the banking demonstration

Repository: https://github.com/Yash40000/TDM_NEXUS (private; sign in with an authorized account).

Open https://github.com/Yash40000/TDM_NEXUS/releases/latest and download:

* **TDM-Nexus-Complete-With-Banking-Demo.zip** — the entire tracked Nexus project, including frontend, backend, migrations, documentation and demo source, plus a prebuilt runnable banking demo. Existing tracked encrypted portable state is included as its actual file, not a Git LFS pointer. Its recovery key is not included.
* **TDM-Nexus-Banking-Demo.zip** — the smaller standalone banking demo with its executable JAR, launchers, guide and tests.
* **SHA256SUMS.txt** — checksums for both downloads.

The combined ZIP contains `TDM_NEXUS/` (the complete tracked project) and `Runnable-banking-demo/` (the executable demo). It does not include `.git`, local credentials, AI keys, untracked files, node_modules, existing live database files or this laptop's process state. The tracked encrypted state bundle is a prior snapshot, not a new export of current live databases. The new banking lab does not need that bundle: it creates fresh fictional H2 source data automatically.

## Run the banking demonstration

Install Java 17 or later; Java 21 is recommended and was tested. Extract the combined ZIP and run:

```powershell
cd .\Runnable-banking-demo
powershell -NoProfile -ExecutionPolicy Bypass -File .\start-demo.ps1
```

Open the bank at http://127.0.0.1:19091 and workbench at http://127.0.0.1:19092. No Maven, Node, PostgreSQL, Internet connection or AI key is needed to run these two packaged applications. Optional external browser tests need Node and Playwright. See the included README for the presentation sequence, tests and limitations.

## Run the full Nexus platform

The banking demo also includes a file-based legacy batch simulator at http://127.0.0.1:19091/legacy.html. Prepare files from a completed workbench run, then process and reconcile them in that console. `MAINFRAME_DEMO.md` covers EBCDIC files, COBOL copybooks, acknowledgements and recovery. This is a local simulator, not a z/OS runtime.

The main platform is **source code**, not a prebuilt runtime in this archive. Java/Maven, Node and the platform's PostgreSQL metadata database are required. Follow `TDM_NEXUS/docs/enterprise/PORTABLE_WORKSPACE_MIGRATION.md` to restore the existing encrypted snapshot (requires the separately held original recovery key), or the project installation documentation for a fresh environment. Build the backend and install/build the frontend. No production credentials are supplied by the new banking demo.

The full-platform connector script is `TDM_NEXUS/demo/banking-lab/register-with-nexus.ps1`. It registers the running H2 bank source/QA connections and creates an Entity Architecture draft through authenticated Nexus APIs. It does not bypass normal rules, publish policies or automatically run a full-platform self-service flow. This connector still needs live main-platform verification; the offline banking workbench uses actual Nexus engines with explicit form-driven requests.

GitHub **Code → Download ZIP** also contains all tracked source, but it does not contain the compiled banking JAR and may contain a Git LFS pointer for encrypted state. Use the release asset for the combined package described above.

## Recreate the combined package

Build/test and package `demo/banking-lab` first (stop its Java processes before rebuilding on Windows). Then, with all intended source files tracked or staged:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\release\package-banking-workspace.ps1
```

The packager refuses unresolved LFS pointers and checks that the compiled banking demo ZIP exists. Output is placed in the ignored `demo/banking-lab/target/` folder. It includes tracked working-tree content, so commit/review changes before publishing a release.
