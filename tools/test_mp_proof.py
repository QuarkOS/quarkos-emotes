import hashlib
import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MP_PROOF = ROOT / "tools" / "mp_proof.sh"


def build_inert_jar(work_dir: Path, jar_path: Path) -> None:
    src_dir = work_dir / "src"
    cls_dir = work_dir / "classes"
    src_dir.mkdir(parents=True, exist_ok=True)
    cls_dir.mkdir(parents=True, exist_ok=True)
    java_src = src_dir / "InertMarker.java"
    java_src.write_text(
        "public class InertMarker {\n"
        "  public static void main(String[] args) {\n"
        "    System.out.println(\"INERT_MARKER_EXECUTED\");\n"
        "  }\n"
        "}\n",
        encoding="utf-8",
    )
    subprocess.run(
        ["javac", "-d", str(cls_dir), str(java_src)],
        check=True,
        capture_output=True,
        text=True,
    )
    subprocess.run(
        ["jar", "cfe", str(jar_path), "InertMarker", "-C", str(cls_dir), "."],
        check=True,
        capture_output=True,
        text=True,
    )


def run_mp_proof_vanilla(out_dir: Path, extra_env: dict[str, str | None]) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env["MP_TIMEOUT_SCALE"] = "1"
    env["http_proxy"] = "http://127.0.0.1:1"
    env["https_proxy"] = "http://127.0.0.1:1"
    for k, v in extra_env.items():
        if v is None:
            env.pop(k, None)
        else:
            env[k] = v
    return subprocess.run(
        ["timeout", "20", "bash", str(MP_PROOF), "fabric", "1.21.11", str(out_dir), "vanilla", "25598"],
        env=env,
        capture_output=True,
        text=True,
    )


class MpProofVanillaCacheTests(unittest.TestCase):
    def test_preplanted_tmp_jar_is_ignored(self):
        tmp_jar = Path("/tmp/mc-server-1.21.11.jar")
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            out_dir = work / "out"
            xdg = work / "xdg"
            try:
                build_inert_jar(work, tmp_jar)
                res = run_mp_proof_vanilla(out_dir, {"XDG_CACHE_HOME": str(xdg)})
                self.assertNotEqual(res.returncode, 0)
                server_log = (out_dir / "server.log").read_text() if (out_dir / "server.log").exists() else ""
                self.assertNotIn("INERT_MARKER_EXECUTED", server_log)
                self.assertNotIn("INERT_MARKER_EXECUTED", res.stdout + res.stderr)
                cache_dir = xdg / "quarkos-emotes" / "mc-server"
                self.assertTrue(cache_dir.is_dir())
                self.assertEqual(stat.S_IMODE(os.lstat(cache_dir).st_mode), 0o700)
            finally:
                if tmp_jar.exists() or tmp_jar.is_symlink():
                    tmp_jar.unlink()

    def test_tampered_cached_jar_fails_sha1_verification_before_java(self):
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            out_dir = work / "out"
            xdg = work / "xdg"
            cache_dir = xdg / "quarkos-emotes" / "mc-server"
            cache_dir.mkdir(parents=True, mode=0o700)
            cached_jar = cache_dir / "mc-server-1.21.11.jar"
            build_inert_jar(work, cached_jar)
            # Write a mismatched SHA-1 sidecar
            (cache_dir / "mc-server-1.21.11.jar.sha1").write_text("0" * 40 + "\n", encoding="ascii")

            res = run_mp_proof_vanilla(out_dir, {"XDG_CACHE_HOME": str(xdg)})
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("SHA-1 mismatch", res.stderr)
            server_log = (out_dir / "server.log").read_text() if (out_dir / "server.log").exists() else ""
            self.assertNotIn("INERT_MARKER_EXECUTED", server_log)

    def test_symlinked_cached_jar_and_cache_dir_are_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            real_jar = work / "real.jar"
            build_inert_jar(work, real_jar)
            digest = hashlib.sha1(real_jar.read_bytes()).hexdigest()

            # Case 1: symlinked JAR inside private cache dir
            xdg1 = work / "xdg1"
            cache_dir1 = xdg1 / "quarkos-emotes" / "mc-server"
            cache_dir1.mkdir(parents=True, mode=0o700)
            os.symlink(real_jar, cache_dir1 / "mc-server-1.21.11.jar")
            (cache_dir1 / "mc-server-1.21.11.jar.sha1").write_text(digest + "\n", encoding="ascii")
            out1 = work / "out1"
            res1 = run_mp_proof_vanilla(out1, {"XDG_CACHE_HOME": str(xdg1)})
            self.assertNotEqual(res1.returncode, 0)
            self.assertIn("symlink", res1.stderr)
            self.assertFalse((out1 / "server.log").exists())

            # Case 2: symlinked cache directory
            xdg2 = work / "xdg2"
            (xdg2 / "quarkos-emotes").mkdir(parents=True, mode=0o700)
            target_dir = work / "target-dir"
            target_dir.mkdir(mode=0o700)
            os.symlink(target_dir, xdg2 / "quarkos-emotes" / "mc-server")
            out2 = work / "out2"
            res2 = run_mp_proof_vanilla(out2, {"XDG_CACHE_HOME": str(xdg2)})
            self.assertNotEqual(res2.returncode, 0)
            self.assertIn("symlink", res2.stderr)
            self.assertFalse((out2 / "server.log").exists())

    def test_unset_home_and_xdg_falls_back_to_private_temp_dir(self):
        tmp_jar = Path("/tmp/mc-server-1.21.11.jar")
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            out_dir = work / "out"
            try:
                build_inert_jar(work, tmp_jar)
                res = run_mp_proof_vanilla(out_dir, {"XDG_CACHE_HOME": None, "HOME": None})
                self.assertNotEqual(res.returncode, 0)
                server_log = (out_dir / "server.log").read_text() if (out_dir / "server.log").exists() else ""
                self.assertNotIn("INERT_MARKER_EXECUTED", server_log)
            finally:
                if tmp_jar.exists() or tmp_jar.is_symlink():
                    tmp_jar.unlink()

    def test_valid_cached_jar_with_matching_sidecar_passes_offline_verification(self):
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            out_dir = work / "out"
            xdg = work / "xdg"
            cache_dir = xdg / "quarkos-emotes" / "mc-server"
            cache_dir.mkdir(parents=True, mode=0o755)  # intentionally loose; script must tighten to 0700
            cached_jar = cache_dir / "mc-server-1.21.11.jar"
            build_inert_jar(work, cached_jar)
            digest = hashlib.sha1(cached_jar.read_bytes()).hexdigest()
            (cache_dir / "mc-server-1.21.11.jar.sha1").write_text(digest + "\n", encoding="ascii")

            res = run_mp_proof_vanilla(out_dir, {"XDG_CACHE_HOME": str(xdg)})
            # Cache directory permissions must be tightened to 0700
            self.assertEqual(stat.S_IMODE(os.lstat(cache_dir).st_mode), 0o700)
            # Verification succeeded and invoked java -jar on the verified cached JAR
            server_log = (out_dir / "server.log").read_text() if (out_dir / "server.log").exists() else ""
            self.assertIn("INERT_MARKER_EXECUTED", server_log)
            # Inert JAR exits immediately without printing "Done (", so await_log fails cleanly
            self.assertNotEqual(res.returncode, 0)


if __name__ == "__main__":
    unittest.main()
