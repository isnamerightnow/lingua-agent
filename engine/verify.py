"""Local integration checks. Use only with a dedicated demo database."""

import io, json, re, sys, argparse, itertools
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
import requests, websocket, openpyxl, pymupdf
from docx import Document

cli = argparse.ArgumentParser()
cli.add_argument("--run-demo-transactions", action="store_true", required=True)
cli.add_argument("--out", default="samples")
cli.add_argument("--port", type=int, default=7002)
args = cli.parse_args()
out = Path(args.out)
out.mkdir(exist_ok=True, parents=True)
base = f"http://127.0.0.1:{args.port}"


def call(path, body=None, code=200, verb=None):
    r = requests.request(
        verb or ("GET" if body is None else "POST"),
        base + "/api/" + path,
        json=body,
        timeout=120,
    )
    assert r.status_code == code, (path, r.status_code, r.text[:150])
    return r.json() if r.content else None


def balance():
    return call("settings")["account"]["balance"]


def tr(s, a, b):
    return call("translate", dict(src=a, dst=b, text=s, cloud=False))


def file(ext, data, code=200, source="en", target="zh"):
    r = requests.post(
        base + "/api/document",
        headers={"X-Lingua": "1"},
        files={"file": ("test." + ext, data)},
        data={"src": source, "dst": target},
        timeout=120,
    )
    assert r.status_code == code, (
        ext,
        r.status_code,
        r.text[:190] if code != r.status_code else None,
    )
    if code == 200:
        (out / ("example." + ext)).write_bytes(data)
        (out / ("translated." + ext)).write_bytes(r.content)
        print(ext, "output", len(r.content), r.headers["X-Blocks"], "blocks")
        return io.BytesIO(r.content)


assert not call("settings")["cloud"]
assert requests.get(base, timeout=6).status_code == 200
print("settings", call("settings"))
samples = {
    "zh": "我喜欢学习外语。",
    "en": "I like reading books.",
    "ja": "明日の会議は何時ですか？",
    "ko": "오늘 날씨가 좋습니다.",
}
patterns = {"zh": "[一-鿿]", "en": "[a-zA-Z]", "ja": "[ぁ-ヿ一-鿿]", "ko": "[가-힣]"}
for a, b in itertools.permutations(samples, 2):
    d = tr(samples[a], a, b)
    output = d["entry"]["translated"]
    print(a, b, "->", output)
    assert output != samples[a] and re.search(patterns[b], output)
assert tr(samples["en"], "auto", "zh")["cached"]
print("12 directions and Redis PASS")
term = {"term": "城市交通", "preferred": "Urban Mobility", "src": "zh", "dst": "en"}
call("terms", term)
t = next(d for d in call("terms") if d["term"] == term["term"])
try:
    result = tr("城市交通", "zh", "en")
    assert result["entry"]["translated"] == "Urban Mobility" and result["matches"]
finally:
    call("terms/" + str(t["id"]), verb="DELETE")
print("glossary PASS")
ws = websocket.create_connection(f"ws://127.0.0.1:{args.port}/conversation", timeout=30)
for a, b in [("zh", "en"), ("en", "zh")]:
    ws.send(json.dumps(dict(text=samples[a], src=a, dst=b)))
    r = json.loads(ws.recv())
    assert r["entry"]["kind"] == "对话" and r["entry"]["dst"] == b
ws.close()
print("WebSocket bidirectional PASS")
existing = call("terms")
for a, b in [("Meeting minutes", "会议纪要"), ("Total", "合计")]:
    if not any(
        t["src"] == "en" and t["dst"] == "zh" and t["term"] == a for t in existing
    ):
        call("terms", dict(src="en", dst="zh", term=a, preferred=b))
doc = Document()
doc.add_heading("Meeting minutes", 1)
doc.add_paragraph("The meeting starts at ten.")
doc.add_table(rows=1, cols=1).cell(0, 0).text = "Thank you."
buf = io.BytesIO()
doc.save(buf)
x = Document(file("docx", buf.getvalue()))
assert (
    x.paragraphs[0].text == "会议纪要"
    and re.search("[一-鿿]", x.paragraphs[1].text)
    and re.search("[一-鿿]", x.tables[0].cell(0, 0).text)
)
book = openpyxl.Workbook()
sh = book.active
sh.append(["Product name", "Price", "Total"])
sh.append(["Coffee", 15, "=B2*2"])
sh.merge_cells("A4:C4")
sh["A4"] = "Thank you."
buf = io.BytesIO()
book.save(buf)
x = openpyxl.load_workbook(file("xlsx", buf.getvalue())).active
assert (
    x["C1"].value == "合计"
    and x["B2"].value == 15
    and x["C2"].value == "=B2*2"
    and re.search("[一-鿿]", x["A1"].value)
    and "A4:C4" in str(x.merged_cells)
)
pdf = pymupdf.open()
page = pdf.new_page()
page.insert_text((60, 80), "Welcome to our office.")
page.insert_text((60, 130), "We will meet on Friday.")
raw = pdf.tobytes()
pdf.close()
result = file("pdf", raw)
pdf = pymupdf.open(stream=result.getvalue(), filetype="pdf")
text = pdf[0].get_text()
assert "Welcome" in text and re.search("[一-鿿]", text), text[:250]
pdf[0].get_pixmap().save(out / "pdf-preview.png")
print("Reopened 3 exported formats PASS")
start = balance()
file("pdf", b"not_pdf", 400)
file("exe", b"invalid", 400)
call("translate", {"text": "", "src": "en", "dst": "zh"}, 400)
call("translate", {"text": "Hello", "src": "en", "dst": "en"}, 400)
assert balance() == start
print("4 rejects, balance unchanged PASS")
o = call("orders/0", {})
with ThreadPoolExecutor(max_workers=8) as pool:
    results = list(
        pool.map(lambda _: call("orders/" + o["id"] + "/simulate", {}), range(8))
    )
assert all(t["status"] == "paid" for t in results)
assert balance() == start + o["credits"]
other = call("orders/1", {})
call("orders/" + other["id"] + "/cancel", {})
assert call("orders/" + other["id"] + "/simulate", {})["status"] == "cancelled"
assert balance() == start + o["credits"]
print("8 simulate requests, 1 credit; cancelled order unchanged PASS")
print("ALL PASS")
