"""Offline browser smoke test; requires a locally installed Playwright Chromium."""
import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile

from playwright.sync_api import sync_playwright


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--measured", choices=["8.0.20", "8.0.44", "8.4.4"])
    args = parser.parse_args()
    token = secrets.token_hex(24)
    jar = Path("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").resolve()
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        row = dict(checksum="AB", calls=5, totalSeconds=20, _private=dict(sourceSql="PRIVATE_MARKER"),
                   findings=[dict(code="COL.001", locations=[dict(path="root/table")])],
                   optimization=dict(decision=dict(status="NO_GAIN"), baseline=dict(rowsExaminedMedian=42),
                                     candidates=[dict(id="C1", serverMsMedian=1.5, sql="PRIVATE_MARKER")]))
        (folder / "report.json").write_text(json.dumps(dict(items=[row])))
        entries = [dict(id=k, tokenEnv="MPA_UI_TOKEN", report="report.json") for k in ("alpha", "beta")]
        if args.measured:
            import hashlib
            root = Path("target/auto-optimize") / args.measured
            run = max(root.glob("run-*"), key=lambda p: p.stat().st_mtime_ns)
            meta = json.loads((run / "meta.json").read_bytes())
            assert meta["version"] == args.measured and meta["jar"] == hashlib.sha256(jar.read_bytes()).hexdigest()
            entries[1]["report"] = str((run / "report.json").resolve())
            trial = json.loads((run / "report.json").read_bytes())["items"][0]["optimization"]
        (folder / "service.json").write_text(json.dumps(dict(version=1, instances=entries)))
        proc = subprocess.Popen(["java", "-jar", str(jar), "serve", "--config", "service.json"],
                                cwd=folder, env=dict(os.environ, MPA_UI_TOKEN=token),
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            url = proc.stdout.readline().strip()
            assert url.startswith("http://127.0.0.1:")
            with sync_playwright() as p:
                browser = p.chromium.launch()
                page = browser.new_page()
                page.route("**/*", lambda r: r.continue_() if r.request.url.startswith(url) else r.abort())
                page.set_default_timeout(5000)
                page.goto(url)
                page.fill("#token", token)
                page.click("#connect")
                page.wait_for_selector("article")
                page.click("summary")
                body = page.inner_text("body")
                for expected in ("NO_GAIN", "42", "1.5", "COL.001", "root/table"):
                    assert expected in body, expected
                assert "PRIVATE_MARKER" not in page.content() and token not in page.content()
                page.select_option("#instance", "beta")
                page.locator("#status").filter(has_text="beta").wait_for()
                if args.measured:
                    assert page.locator("article").count() == 8
                    first = page.locator("article").first
                    assert trial["decision"]["status"] in first.inner_text()
                    assert first.locator("tbody tr").count() == 2
                    values = first.locator("tbody tr").nth(1).locator("td").all_inner_texts()
                    assert values[:4] == ["C1", "是", "2", "-11,998"], values
                    assert "2024-02-29" not in page.content()
                    first.locator("summary").click()
                    assert "SQL [28, 57)" in first.inner_text()
                page.set_viewport_size(dict(width=375, height=760))
                assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth")
                page.click("#reload")
                page.wait_for_selector("article")
                page.click("#exit")
                assert not page.query_selector("article") and not page.input_value("#token")
                assert page.evaluate("!localStorage.length && !sessionStorage.length")
                browser.close()
        finally:
            proc.terminate()
            _, audit = proc.communicate(timeout=10)
            assert token not in audit and "PRIVATE_MARKER" not in audit
        print("PASS: loopback UI, evidence, instance switch, refresh, mobile layout, logout and redaction")


if __name__ == "__main__":
    main()
