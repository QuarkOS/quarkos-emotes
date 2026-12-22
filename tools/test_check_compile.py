import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from check_compile import check, preprocess


class StonecutterPreprocessTests(unittest.TestCase):
    def test_replacements_are_bidirectional_and_include_substrings(self):
        source='Identifier ResourceLocation AvatarRenderer PlayerRenderer getPlayerRenderer'
        self.assertEqual('ResourceLocation ResourceLocation PlayerRenderer PlayerRenderer getPlayerRenderer',preprocess(source,'1.21.1','fabric'))
        self.assertEqual('Identifier Identifier AvatarRenderer AvatarRenderer getAvatarRenderer',preprocess(source,'1.21.11','fabric'))
    def test_inactive_loader_and_version_branches_are_stripped_before_replacement(self):
        source='''//? if fabric {
//? if >=1.21.11 {
AvatarRenderer
//?} else {
/*PlayerRenderer
*///?}
//?}
'''
        self.assertEqual('AvatarRenderer',preprocess(source,'1.21.11','fabric'))
        self.assertEqual('PlayerRenderer',preprocess(source,'1.21.1','fabric'))
        self.assertEqual('',preprocess(source,'1.21.1','forge'))


class CheckTempDirIsolationTests(unittest.TestCase):
    def setUp(self):
        self._workdir = tempfile.TemporaryDirectory()
        self.addCleanup(self._workdir.cleanup)
        root = Path(self._workdir.name)
        main_java = root / 'src' / 'main' / 'java' / 'dev' / 'quarkos' / 'emotes' / 'FabricEmotesClient.java'
        main_java.parent.mkdir(parents=True, exist_ok=True)
        main_java.write_text('package dev.quarkos.emotes;\npublic class FabricEmotesClient {}\n')
        harness_java = root / 'src' / 'main' / 'java' / 'dev' / 'quarkos' / 'emotes' / 'harness' / 'ProofHarness.java'
        harness_java.parent.mkdir(parents=True, exist_ok=True)
        harness_java.write_text('package dev.quarkos.emotes.harness;\npublic class ProofHarness {}\n')
        orig_cwd = os.getcwd()
        os.chdir(root)
        self.addCleanup(os.chdir, orig_cwd)

    def test_check_ignores_shared_tmp_symlinks_and_uses_private_tempdir(self):
        shared_root = Path('/tmp/emotes-check')
        existed_before = shared_root.exists()
        target_dir = shared_root / 'fabric' / '1.21.11'
        src_dir = target_dir / 'src' / 'dev' / 'quarkos' / 'emotes'
        src_dir.mkdir(parents=True, exist_ok=True)

        with tempfile.TemporaryDirectory() as canary_dir:
            canary = Path(canary_dir) / 'canary.txt'
            canary_content = 'untouched-canary-content\n'
            canary.write_text(canary_content)

            arg_symlink = target_dir / 'javac.args'
            java_symlink = src_dir / 'FabricEmotesClient.java'
            for link in (arg_symlink, java_symlink):
                if link.exists() or link.is_symlink():
                    link.unlink()
                link.symlink_to(canary)

            def cleanup_shared():
                for link in (arg_symlink, java_symlink):
                    if link.exists() or link.is_symlink():
                        link.unlink()
                if not existed_before:
                    shutil.rmtree(shared_root, ignore_errors=True)

            self.addCleanup(cleanup_shared)

            observed_dirs = []

            def fake_run(cmd, capture_output=True, text=True):
                argfile = Path(cmd[1].lstrip('@'))
                tmpdir = argfile.parent
                observed_dirs.append(tmpdir)
                self.assertNotEqual(tmpdir.resolve(), target_dir.resolve())
                self.assertFalse(tmpdir.resolve().is_relative_to(shared_root.resolve()))
                self.assertTrue(argfile.is_file())
                self.assertTrue((tmpdir / 'src' / 'dev' / 'quarkos' / 'emotes' / 'FabricEmotesClient.java').is_file())
                st = tmpdir.stat()
                self.assertEqual(stat.S_IMODE(st.st_mode), 0o700)
                if hasattr(os, 'getuid'):
                    self.assertEqual(st.st_uid, os.getuid())
                return subprocess.CompletedProcess(cmd, 0, stdout='ok\n', stderr='')

            with mock.patch('check_compile.subprocess.run', side_effect=fake_run):
                result = check('1.21.11', 'fabric')

            self.assertEqual(result, ('fabric', '1.21.11', 0, 'ok\nok\n'))
            self.assertEqual(canary.read_text(), canary_content)
            self.assertEqual(len(observed_dirs), 2)
            self.assertEqual(observed_dirs[0], observed_dirs[1])
            self.assertFalse(observed_dirs[0].exists())

    def test_check_cleans_up_tempdir_on_exception(self):
        observed_dirs = []

        def failing_run(cmd, capture_output=True, text=True):
            observed_dirs.append(Path(cmd[1].lstrip('@')).parent)
            raise FileNotFoundError('javac missing')

        with mock.patch('check_compile.subprocess.run', side_effect=failing_run):
            with self.assertRaises(FileNotFoundError):
                check('1.21.11', 'fabric')

        self.assertEqual(len(observed_dirs), 1)
        self.assertFalse(observed_dirs[0].exists())

    def test_check_optional_out_dir_persists_output_log(self):
        def fake_run(cmd, capture_output=True, text=True):
            return subprocess.CompletedProcess(cmd, 1, stdout='compile ', stderr='error')

        with tempfile.TemporaryDirectory() as caller_dir:
            with mock.patch('check_compile.subprocess.run', side_effect=fake_run):
                result = check('1.21.11', 'fabric', out_dir=caller_dir)

            self.assertEqual(result, ('fabric', '1.21.11', 1, 'compile error'))
            persisted = Path(caller_dir) / 'fabric' / '1.21.11' / 'output.txt'
            self.assertTrue(persisted.is_file())
            self.assertEqual(persisted.read_text(), 'compile error')


if __name__=='__main__':unittest.main()
