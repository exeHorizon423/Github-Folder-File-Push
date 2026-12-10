import os, re, io, sys, stat, struct, hashlib, shutil, subprocess, urllib.request, zipfile, glob, json

OLD = b"/data/data/com.termux"
NEW = b"/data/data/io.gitpush"
assert len(OLD) == len(NEW), "prefix rewrite must keep the byte length"
MIRRORS = ["https://packages.termux.dev/apt/termux-main",
           "https://packages-cf.termux.dev/apt/termux-main",
           "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main",
           "https://mirror.accum.se/mirror/termux.dev/apt/termux-main"]
WANT = ["git", "python", "python-pip", "nano", "bash", "dash", "coreutils", "grep", "sed", "findutils", "diffutils",
        "less", "ncurses-utils", "tar", "gzip", "openssl", "ca-certificates", "curl"]
EXCLUDE = {"apt", "dpkg", "termux-keyring", "termux-licenses", "termux-exec", "termux-tools", "termux-am",
           "termux-am-socket", "termux-core", "resolv-conf", "command-not-found", "termux-auth"}
ROOT = os.environ.get("GFP_ROOT", os.getcwd())
WORK = "/tmp/rt_work"
shutil.rmtree(WORK, ignore_errors=True)
os.makedirs(f"{WORK}/debs"); os.makedirs(f"{WORK}/ex")

def get(url, timeout=180):
    req = urllib.request.Request(url, headers={"User-Agent": "gfp-builder/1.0"})
    return urllib.request.urlopen(req, timeout=timeout).read()

index, base = None, None
for m in MIRRORS:
    try:
        print("index from", m)
        index = get(f"{m}/dists/stable/main/binary-aarch64/Packages").decode("utf-8", "replace")
        base = m
        break
    except Exception as e:
        print("  failed:", e)
if not index:
    raise SystemExit("Could not download the Termux package index from any mirror")

pkgs, provides = {}, {}
for block in index.split("\n\n"):
    d, key = {}, None
    for line in block.split("\n"):
        if line.startswith((" ", "\t")) and key:
            d[key] += "\n" + line.strip()
        elif ":" in line:
            key, v = line.split(":", 1)
            d[key.strip()] = v.strip()
    n = d.get("Package")
    if n and n not in pkgs:
        pkgs[n] = d
        for p in d.get("Provides", "").split(","):
            p = re.sub(r"\(.*?\)", "", p).strip()
            if p:
                provides.setdefault(p, n)

def deps_of(d):
    out = []
    for field in ("Pre-Depends", "Depends"):
        for dep in d.get(field, "").split(","):
            for alt in dep.split("|"):
                name = re.sub(r"\(.*?\)", "", alt).strip()
                if not name:
                    continue
                name = provides.get(name, name) if name not in pkgs else name
                if name in pkgs:
                    out.append(name)
                    break
    return out

order, seen, stack = [], set(), list(WANT)
missing = [w for w in WANT if w not in pkgs]
if missing:
    raise SystemExit(f"Packages missing from repository: {missing}")
while stack:
    n = stack.pop()
    if n in seen or n in EXCLUDE:
        continue
    seen.add(n)
    order.append(n)
    stack.extend(deps_of(pkgs[n]))
print(f"{len(order)} packages resolved:", ", ".join(sorted(order)))

for n in order:
    d = pkgs[n]
    fn = d["Filename"]
    dest = f"{WORK}/debs/{os.path.basename(fn)}"
    ok = False
    for m in [base] + [x for x in MIRRORS if x != base]:
        try:
            data = get(f"{m}/{fn}")
            if d.get("SHA256") and hashlib.sha256(data).hexdigest() != d["SHA256"]:
                raise ValueError("sha256 mismatch")
            open(dest, "wb").write(data)
            ok = True
            break
        except Exception as e:
            print(f"  {n}: {m} failed ({e})")
    if not ok:
        raise SystemExit(f"Could not download {n}")
    subprocess.run(["dpkg-deb", "-x", dest, f"{WORK}/ex"], check=True)
print("✅ downloaded and unpacked", len(order), "packages")

SRC = f"{WORK}/ex/data/data/com.termux/files/usr"
assert os.path.isdir(SRC), "unexpected package layout"
STAGE = f"{WORK}/stage"
os.makedirs(STAGE)
shutil.move(SRC, f"{STAGE}/usr")
usr = f"{STAGE}/usr"

# ---- trim, python tweaks ----------------------------------------------------------
for rel in ["share/man", "share/doc", "share/info", "share/locale", "share/bash-completion", "include", "share/examples"]:
    shutil.rmtree(f"{usr}/{rel}", ignore_errors=True)
pydirs = sorted(glob.glob(f"{usr}/lib/python3.*"))
pydirs = [p for p in pydirs if os.path.isdir(p)]
assert pydirs, "python stdlib missing"
PYDIR = pydirs[0]
PYVER = os.path.basename(PYDIR).replace("python", "")
print("Python", PYVER)
for rel in ["test", "idlelib", "turtledemo", "tkinter", "lib2to3/tests", "unittest/test"]:
    shutil.rmtree(f"{PYDIR}/{rel}", ignore_errors=True)
for f in glob.glob(f"{PYDIR}/EXTERNALLY-MANAGED"):
    os.remove(f)  # let `pip install` work like a normal Python
for p in ["bin/sh"]:
    if not os.path.lexists(f"{usr}/{p}"):
        os.symlink("dash" if os.path.exists(f"{usr}/bin/dash") else "bash", f"{usr}/{p}")

# ---- requests (pure Python wheels installed into the ARM64 site-packages) --------------
SP = f"{PYDIR}/site-packages"
os.makedirs(SP, exist_ok=True)
subprocess.run([sys.executable, "-m", "pip", "install", "--quiet", "--no-compile", "--break-system-packages", "--target", f"{WORK}/pure",
                "requests", "certifi", "urllib3", "idna", "charset_normalizer"], check=True)
for root, dirs, files in os.walk(f"{WORK}/pure"):
    for f in files:
        if f.endswith((".so", ".pyd")):
            os.remove(os.path.join(root, f))  # x86 build artefacts; the pure-Python fallbacks stay
for item in os.listdir(f"{WORK}/pure"):
    if item in ("bin", "__pycache__"):
        continue
    s, d = f"{WORK}/pure/{item}", f"{SP}/{item}"
    shutil.rmtree(d, ignore_errors=True) if os.path.isdir(d) else None
    shutil.copytree(s, d) if os.path.isdir(s) else shutil.copy2(s, d)
for need in ["requests", "certifi", "urllib3", "idna", "charset_normalizer"]:
    assert os.path.isdir(f"{SP}/{need}"), f"{need} missing from site-packages"
cert = f"{usr}/etc/tls/cert.pem"
if not os.path.exists(cert):
    os.makedirs(os.path.dirname(cert), exist_ok=True)
    import certifi
    shutil.copy(certifi.where(), cert)
    print("CA bundle taken from certifi")

# ---- app scripts ----------------------------------------------------------------------
PY_SHEBANG = "#!/data/data/io.gitpush/files/usr/bin/python3\n"
os.makedirs(f"{usr}/etc/gfp", exist_ok=True)
open(f"{usr}/bin/git-credential-gfp", "w").write(PY_SHEBANG + r'''
# Git credential helper: asks the app (same UID only) for the GitHub token over an abstract UNIX socket.
import socket, sys
def main():
    if len(sys.argv) < 2 or sys.argv[1] != "get":
        return
    req = {}
    for line in sys.stdin:
        line = line.strip()
        if not line:
            break
        k, _, v = line.partition("=")
        req[k] = v
    if req.get("protocol") != "https" or req.get("host", "").lower() != "github.com":
        return
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(5)
    try:
        s.connect("\0io.gitpush.cred")
        s.sendall(b"GET github.com\n")
        buf = b""
        while True:
            c = s.recv(4096)
            if not c:
                break
            buf += c
    except OSError:
        return
    finally:
        s.close()
    sys.stdout.write(buf.decode("utf-8", "replace"))
main()
''')
open(f"{usr}/bin/gfp-selftest", "w").write(PY_SHEBANG + r'''
import json, ssl, subprocess, sys
def run(*a):
    try:
        return subprocess.run(a, capture_output=True, text=True, timeout=30).stdout.strip().splitlines()[0]
    except Exception as e:
        return f"ERROR {e}"
print("== Runtime ==")
print("git      :", run("git", "--version"))
print("python   :", sys.version.split()[0], "|", ssl.OPENSSL_VERSION)
print("nano     :", run("nano", "--version"))
try:
    import requests, certifi
except ImportError as e:
    print("requests : MISSING", e); sys.exit(1)
print("requests :", requests.__version__, "| CA bundle:", certifi.where())
print("\n== HTTPS requests (certificate verification ON) ==")
hosts = ["https://httpbin.org", "https://postman-echo.com"]
fails = 0
for method, path in [("GET", "/get"), ("POST", "/post"), ("PUT", "/put"), ("PATCH", "/patch"), ("DELETE", "/delete")]:
    ok = False
    for h in hosts:
        try:
            kw = {"json": {"hello": method}} if method != "GET" and method != "DELETE" else {}
            r = requests.request(method, h + path, timeout=20, **kw)
            print(f"{method:6} {h+path:40} -> {r.status_code} ({len(r.content)} bytes)")
            ok = r.status_code == 200
            if ok:
                break
        except Exception as e:
            print(f"{method:6} {h+path:40} -> {type(e).__name__}")
    fails += 0 if ok else 1
try:
    r = requests.get("https://api.github.com/zen", timeout=20)
    print("GET    https://api.github.com/zen             ->", r.status_code, r.text[:60])
except Exception as e:
    print("GET    api.github.com ->", type(e).__name__); fails += 1
try:
    requests.get("https://expired.badssl.com/", timeout=15)
    print("TLS verification: WARNING - expired certificate was accepted")
except requests.exceptions.SSLError:
    print("TLS verification: expired certificate correctly REJECTED")
except Exception as e:
    print("TLS verification test skipped:", type(e).__name__)
print("\nRESULT:", "ALL METHODS OK" if not fails else f"{fails} request(s) failed (network?)")
sys.exit(1 if fails else 0)
''')
open(f"{usr}/etc/gfp/bashrc", "w").write(r'''# Git Folder & File Push shell setup
export PS1='\[\e[1;32m\]gfp\[\e[0m\]:\[\e[1;34m\]\w\[\e[0m\] \$ '
alias ls='ls --color=auto'; alias ll='ls -la'; alias py='python3'; alias python='python3'
alias gs='git status'; alias gl='git log --oneline -n 15'
cd "$HOME" 2>/dev/null
if [ ! -f "$HOME/hello.py" ]; then
cat > "$HOME/hello.py" <<'EOF'
import requests
r = requests.get("https://api.github.com/zen", timeout=15)
print(r.status_code, r.text)
EOF
fi
if [ -z "$GFP_BANNER" ]; then
  export GFP_BANNER=1
  echo -e "\e[1;32mGit Folder & File Push\e[0m terminal (ARM64: bundled git, python3, pip, requests, nano)"
  echo "Try:  gfp-selftest   |   nano hello.py   |   python hello.py   |   git clone <url>"
  echo "Home is app-private storage; use DIRECT FOLDER & FILE PUSH for files on your phone."
fi
''')

# ---- rewrite the hard-coded Termux prefix (same length -> binaries stay valid) ----------------
patched = 0
for root, dirs, files in os.walk(STAGE):
    for f in files:
        p = os.path.join(root, f)
        if os.path.islink(p) or not os.path.isfile(p):
            continue
        data = open(p, "rb").read()
        if OLD in data:
            open(p, "wb").write(data.replace(OLD, NEW))
            patched += 1
links = {}
for root, dirs, files in os.walk(STAGE):
    for n in dirs + files:
        p = os.path.join(root, n)
        if os.path.islink(p):
            t = os.readlink(p)
            if OLD.decode() in t:
                os.remove(p); os.symlink(t.replace(OLD.decode(), NEW.decode()), p)
print(f"✅ prefix rewritten in {patched} files")

# ---- verification: every ELF is AArch64 and every NEEDED library exists --------------------------
SYS = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libandroid.so", "libstdc++.so", "libEGL.so",
       "libGLESv2.so", "libvulkan.so", "libOpenSLES.so", "libjnigraphics.so", "libnativewindow.so", "libsync.so"}
provided = set()
for root, dirs, files in os.walk(f"{usr}/lib"):
    provided.update(files)
elf_files, bad_arch = [], []
for root, dirs, files in os.walk(STAGE):
    for f in files:
        p = os.path.join(root, f)
        if os.path.islink(p):
            continue
        with open(p, "rb") as fh:
            h = fh.read(20)
        if h[:4] == b"\x7fELF":
            elf_files.append(p)
            if h[4] != 2 or struct.unpack("<H", h[18:20])[0] != 183:
                bad_arch.append(p)
assert not bad_arch, f"non-AArch64 ELF files: {bad_arch[:5]}"
print(f"✅ {len(elf_files)} ELF files, all AArch64")
unresolved = {}
for p in elf_files:
    out = subprocess.run(["readelf", "-d", p], capture_output=True, text=True).stdout
    for m in re.finditer(r"\(NEEDED\).*\[(.+?)\]", out):
        lib = m.group(1)
        if lib not in provided and lib not in SYS:
            unresolved.setdefault(lib, []).append(os.path.relpath(p, usr))
core = ["bin/git", "bin/nano", "bin/bash", "bin/dash", "libexec/git-core/git-remote-https"]
core_bad = {l: [x for x in v if x in core or "lib-dynload/_ssl" in x or "lib-dynload/_hashlib" in x or "bin/python" in x] for l, v in unresolved.items()}
core_bad = {l: v for l, v in core_bad.items() if v}
for l, v in unresolved.items():
    print("  note: unresolved", l, "needed by", v[:3])
assert not core_bad, f"core binaries need libraries that are not bundled: {core_bad}"
must = ["bin/git", "bin/python3", "bin/nano", "bin/bash", "bin/sh", "bin/git-credential-gfp", "etc/tls/cert.pem",
        "libexec/git-core/git-remote-https", "lib/libssl.so.3" if os.path.exists(f"{usr}/lib/libssl.so.3") else "lib/libssl.so"]
for m in must:
    assert os.path.lexists(f"{usr}/{m}"), f"missing in runtime: {m}"
assert os.path.isdir(f"{PYDIR}/site-packages/pip"), "pip missing (python-pip package)"
assert glob.glob(f"{PYDIR}/lib-dynload/_ssl*.so"), "python _ssl module missing"
assert os.path.isdir(f"{usr}/share/terminfo"), "terminfo missing (nano/bash need it)"
print("✅ required files present: git, python3, pip, nano, bash, sh, git-remote-https, CA bundle, ssl module, terminfo")

# ---- pack as ZIP + manifest (modes and symlinks) ------------------------------------------------------------------------
exec_list, link_list, entries = [], [], 0
ZIP = "/tmp/gfp_runtime.zip"
with zipfile.ZipFile(ZIP, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    body = []
    for root, dirs, files in os.walk(STAGE):
        dirs.sort()
        for n in sorted(dirs + files):
            p = os.path.join(root, n)
            rel = os.path.relpath(p, STAGE)
            if os.path.islink(p):
                link_list.append(f"L {rel}\t{os.readlink(p)}")
            elif os.path.isdir(p):
                body.append((rel + "/", None))
            else:
                if os.stat(p).st_mode & 0o111 or "/bin/" in "/" + rel or rel.startswith("usr/libexec/"):
                    exec_list.append(f"X {rel}")
                body.append((rel, p))
    manifest = f"COUNT {sum(1 for _, p in body if p)}\n" + "\n".join(exec_list + link_list) + "\n"
    z.writestr("GFP_MANIFEST.txt", manifest)
    z.writestr("usr/tmp/", "")
    for rel, p in body:
        if p is None:
            z.writestr(rel, "")
        else:
            z.write(p, rel)
sz = os.path.getsize(ZIP) / 1e6
print(f"✅ runtime archive: {ZIP} ({sz:.1f} MB), {len(exec_list)} executables, {len(link_list)} symlinks")
shutil.copy(ZIP, os.path.join(ROOT, "app/src/main/assets/gfp_runtime.zip"))
