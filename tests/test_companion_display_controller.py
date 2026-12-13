# Peanuts Native Core v2 - CompanionDisplayController Lifecycle Tests
# SPDX-License-Identifier: GPL-3.0-only
# Copyright (C) 2026 SennNova
"""Verifies Activity-scoped CompanionDisplayController refactoring:
1. Pure-Java CompanionLifecycleState state machine compiles and passes on JDK 17.
2. Companion.java delegates cleanly through a single active controller with zero scattered static state.
3. CompanionDisplayController uses unified hidePresentation/resumePresentation/dismissPresentation
   calling pausePage()/resumePage() + Bridge.frameAgain() with zero internal Class.forName calls.
"""

from __future__ import annotations

import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PEANUTS = ROOT / "app/src/main/java/dev/peanuts"
JVMTEST = ROOT / "app/src/jvmtest/java/dev/peanuts"


class CompanionDisplayControllerTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "no JDK")
    def test_lifecycle_state_machine_jvm(self) -> None:
        with tempfile.TemporaryDirectory(prefix="companion_ctrl_") as td:
            srcs = [
                str(PEANUTS / "ScreenPlace.java"),
                str(PEANUTS / "CompanionLifecycleState.java"),
                str(JVMTEST / "CompanionLifecycleStateJvmTest.java"),
            ]
            subprocess.run(
                ["javac", "-encoding", "UTF-8", "-Xlint:all", "-Werror", "-d", td, *srcs],
                check=True,
            )
            res = subprocess.run(
                ["java", "-cp", td, "dev.peanuts.CompanionLifecycleStateJvmTest"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
            self.assertEqual(res.stdout.strip(), "ok")

    def test_lifecycle_state_is_pure_java(self) -> None:
        src = (PEANUTS / "CompanionLifecycleState.java").read_text(encoding="utf-8")
        self.assertNotIn("import android.", src)
        self.assertNotIn("import dalvik.", src)

    def test_companion_facade_holds_only_active_controller_ref(self) -> None:
        src = (PEANUTS / "Companion.java").read_text(encoding="utf-8")
        static_fields = [m.strip() for m in re.findall(r"^[ \t]*private\s+static\s+(?!final\b).+;", src, re.M)]
        self.assertEqual(
            static_fields,
            ["private static CompanionDisplayController active;"],
            f"Companion must hold only the active controller reference, found: {static_fields}",
        )

    def test_controller_has_no_mutable_static_fields_and_unified_presentation_paths(self) -> None:
        ctrl = (PEANUTS / "CompanionDisplayController.java").read_text(encoding="utf-8")
        mutable_statics = re.findall(r"^\s*(?:private\s+|public\s+)?static\s+(?!final\b|void\b|boolean\b|int\b|String\b|Display\b).+;", ctrl, re.M)
        self.assertEqual(mutable_statics, [], f"unexpected mutable static fields: {mutable_statics}")
        for token in (
            "private boolean hidePresentation()",
            "private boolean resumePresentation()",
            "private void dismissPresentation()",
            "shown.pausePage()",
            "shown.resumePage()",
            "p.pausePage()",
            "p.dismiss()",
            "listenerDm.unregisterDisplayListener(listener)",
        ):
            self.assertIn(token, ctrl)

        pres = (PEANUTS / "CompanionPresentation.java").read_text(encoding="utf-8")
        self.assertIn("void pausePage() { page.stop(); }", pres)
        self.assertIn("Bridge.frameAgain();", pres)
        self.assertIn("page.start();", pres)

        res = subprocess.run(
            [sys.executable, str(ROOT / "scripts/check_no_internal_reflection.py")],
            cwd=ROOT,
            capture_output=True,
            text=True,
        )
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)


if __name__ == "__main__":
    unittest.main()
