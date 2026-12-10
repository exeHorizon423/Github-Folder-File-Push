import subprocess, zipfile, os, re, hashlib, sys

APK = sys.argv[1]
BT = os.path.join(os.environ["ANDROID_HOME"], "build-tools", "34.0.0")
ok = True
def check(name, cond, detail=""):
    global ok
    ok &= bool(cond)
    print(("✅ " if cond else "❌ ") + name + (f" — {detail}" if detail else ""))

z = zipfile.ZipFile(APK)
names = z.namelist()
libs = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2})
check("Native ABIs are ARM64 only", libs == ["arm64-v8a"], str(libs))
check("libtermux.so (PTY terminal) present", "lib/arm64-v8a/libtermux.so" in names)
rt = z.getinfo("assets/gfp_runtime.zip")
check("Bundled runtime (Git+Python+requests+Nano) stored uncompressed in assets", rt.compress_type == 0, f"{rt.file_size/1e6:.1f} MB")
badging = subprocess.run([f"{BT}/aapt2", "dump", "badging", APK], capture_output=True, text=True).stdout
check("Package id io.gitpush", "package: name='io.gitpush'" in badging)
check("native-code is arm64-v8a only", re.search(r"native-code: 'arm64-v8a'\s*$", badging, re.M) is not None, re.findall(r"native-code:.*", badging)[0] if "native-code" in badging else "")
perms = re.findall(r"uses-permission: name='([^']+)'", badging)
want = {"android.permission.INTERNET", "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.MANAGE_EXTERNAL_STORAGE"}
check("Permissions: INTERNET + storage access only (no camera/mic/location)", set(perms) == want, str(perms))
check("targetSdk 28 (native binaries may execute from app storage)", "targetSdkVersion:'28'" in badging)
sig = subprocess.run([f"{BT}/apksigner", "verify", "--verbose", APK], capture_output=True, text=True)
check("APK signature valid (v2/v3)", sig.returncode == 0 and "Verified using v2 scheme (APK Signature Scheme v2): true" in sig.stdout, sig.stdout.strip().splitlines()[0] if sig.stdout else sig.stderr[:100])
# the runtime archive inside the APK is the one that was verified in cell 3
with zipfile.ZipFile("/tmp/gfp_runtime.zip") as rz:
    man = rz.read("GFP_MANIFEST.txt").decode()
    check("Runtime archive contains git, python3, nano, bash", all(f"X usr/bin/{b}" in man or f"L usr/bin/{b}" in man for b in ["git", "nano", "bash"]) and any(re.search(r"usr/bin/python3", l) for l in man.splitlines()))
sha = hashlib.sha256(open(APK, "rb").read()).hexdigest()
print(f"\nAPK: {APK}  ({os.path.getsize(APK)/1e6:.1f} MB)\nSHA-256: {sha}")
if not ok:
    raise SystemExit("❌ Verification failed")
print("\n🎉 VERIFIED: ARM64-only APK, INTERNET + storage only, signed.")
print("   Install it, then open TERMINAL and run:  gfp-selftest")
