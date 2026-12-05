"""Fetch only pinned calling Java sources for compilation; never build native code.

Works on Windows/Linux with Python 3 and Git. Existing checkouts are validated,
never reset or overwritten. Full native builds use Build-CallingAndroid.ps1.
"""
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]


def git(*args, cwd=ROOT):
    return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()


def checkout(path, url, commit, directories):
    if path.exists():
        # -C in a non-repository can resolve its parent; verify the exact root too.
        actual_root = Path(git("rev-parse", "--show-toplevel", cwd=path)).resolve()
        if actual_root != path.resolve() or git("rev-parse", "HEAD", cwd=path) != commit:
            raise RuntimeError(f"Existing checkout differs from reviewed pin: {path.relative_to(ROOT)}")
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        git("init", str(path))
        git("remote", "add", "origin", url, cwd=path)
        git("config", "remote.origin.promisor", "true", cwd=path)
        git("config", "remote.origin.partialclonefilter", "blob:none", cwd=path)
        git("fetch", "--depth=1", "--filter=blob:none", "origin", commit, cwd=path)
        git("sparse-checkout", "init", "--cone", cwd=path)
        git("sparse-checkout", "set", *directories, cwd=path)
        git("checkout", "--detach", "FETCH_HEAD", cwd=path)
    if git("rev-parse", "HEAD", cwd=path) != commit:
        raise RuntimeError("Source pin verification failed")
    for directory in directories:
        if not (path / directory).is_dir():
            raise RuntimeError(f"Required Java directory missing: {directory}")


def main():
    pins = json.loads((ROOT / "native/calling/sources.json").read_text(encoding="utf-8-sig"))
    source = ROOT / ".native/telegram-x-calls"
    checkout(source, pins["telegramX"]["url"], pins["telegramX"]["commit"], ["thirdparty/WebRTC/src/java"])
    module = next(item for item in pins["modules"] if item["path"] == "app/jni/tgvoip/third_party/webrtc")
    # Read the URL from the pinned parent's submodule metadata; the commit comes
    # from our reviewed manifest. No recursive submodule/toolchain build occurs.
    url = git("config", "-f", ".gitmodules", "--get", "submodule.webrtc.url", cwd=source)
    if not url.startswith("https://"):
        raise RuntimeError("Expected HTTPS source URL")
    checkout(source / module["path"], url, module["commit"],
             ["sdk/android/api", "sdk/android/src/java", "rtc_base/java/src"])
    print("Calling Java source pins and required directories verified; no native compilation.")


if __name__ == "__main__":
    main()
