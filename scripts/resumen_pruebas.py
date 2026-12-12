#!/usr/bin/env python3
"""Resume los resultados de las pruebas (XML de JUnit) en un texto corto y legible."""
import glob
import os
import shutil
import sys
import xml.etree.ElementTree as ET

res, out = sys.argv[1], sys.argv[2]
total = fails = skipped = 0
seconds = 0.0
lines = []
failed = []

paths = sorted(glob.glob(os.path.join(res, "**", "*.xml"), recursive=True))
for path in paths:
    try:
        root = ET.parse(path).getroot()
    except Exception as exc:  # XML incompleto si la ejecución se cortó
        lines.append(f"XML ilegible {path}: {exc}")
        continue
    shutil.copy(path, os.path.join(out, os.path.basename(path)))
    suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
    for suite in suites:
        for case in suite.findall("testcase"):
            total += 1
            cls = (case.get("classname") or "?").split(".")[-1]
            name = f"{cls}.{case.get('name')}"
            took = float(case.get("time") or 0)
            seconds += took
            bad = case.find("failure")
            if bad is None:
                bad = case.find("error")
            if case.find("skipped") is not None:
                skipped += 1
                lines.append(f"OMITIDA  {name}")
            elif bad is not None:
                fails += 1
                failed.append((cls, case.get("name")))
                lines.append(f"FALLO    {name} ({took:.1f} s)")
                text = ((bad.get("message") or "") + "\n" + (bad.text or "")).strip()
                for row in text.splitlines()[:160]:
                    lines.append("    " + row[:300])
            else:
                lines.append(f"OK       {name} ({took:.1f} s)")

if total == 0:
    header = "No hay resultados: las pruebas no llegaron a ejecutarse (mira gradle-final.log)."
else:
    header = (
        f"Pruebas: {total} · correctas: {total - fails - skipped} · fallos: {fails} · "
        f"omitidas: {skipped} · {seconds:.0f} s"
    )
with open(os.path.join(out, "resumen.txt"), "w", encoding="utf-8") as fh:
    fh.write(header + "\n\n" + "\n".join(lines) + "\n")

# El registro del dispositivo, solo de las pruebas que fallan.
for cls, name in failed[:12]:
    for log in glob.glob(os.path.join(res, "**", f"logcat-*{cls}-{name}.txt"), recursive=True):
        if os.path.getsize(log) < 3_000_000:
            shutil.copy(log, os.path.join(out, os.path.basename(log)))
print(header)
