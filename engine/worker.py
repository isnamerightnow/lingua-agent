"""Local model and document worker. JSON lines over private stdin/stdout; no network."""

import sys, os, json, io, re, base64, zipfile
from pathlib import Path
import ctranslate2, sentencepiece
from opencc import OpenCC

simplify = OpenCC("t2s")
sys.stdin.reconfigure(encoding="utf-8")
sys.stdout.reconfigure(encoding="utf-8")
model = Path(os.getenv("LINGUA_MODEL", "model"))
sp = sentencepiece.SentencePieceProcessor(
    model_file=str(model / "sentencepiece.bpe.model")
)
translator = ctranslate2.Translator(
    str(model), device="cpu", compute_type="int8", intra_threads=4
)


def parts(s):
    current = ""
    for word in re.findall(r"\s+|[a-zA-Z\d_]+|.", s):
        if len(current) + len(word) > 125 and current:
            yield current
            current = ""
        while len(word) > 125:
            yield word[:125]
            word = word[125:]
        current += word
        if word in ("。", "？", "！", "\n") or (
            word.isspace() and current.rstrip().endswith((".", "!", "?"))
        ):
            yield current
            current = ""
    if current:
        yield current


def translate(texts, src, dst):
    groups = []
    batch = []
    for i, t in enumerate(texts):
        groups.append([])
        for piece in parts(t):
            if not any(c.isalpha() for c in piece):
                groups[-1].append(piece)
                continue
            batch.append((i, len(groups[-1]), piece))
            groups[-1].append("")
    if batch:
        encoded = [
            ["__" + src + "__"] + sp.encode(t.strip(), out_type=str) + ["</s>"]
            for i, j, t in batch
        ]
        result = translator.translate_batch(
            encoded,
            target_prefix=[["__" + dst + "__"] for _ in batch],
            beam_size=3,
            repetition_penalty=1.1,
            max_batch_size=8,
            max_decoding_length=256,
        )
        for (i, j, t), r in zip(batch, result):
            decoded = sp.decode(r.hypotheses[0][1:]).strip()
            if dst == "zh":
                decoded = simplify.convert(decoded)
            if not decoded:
                raise ValueError("模型未生成有效译文")
            groups[i][j] = (
                re.match(r"^\s*", t).group() + decoded + re.search(r"\s*$", t).group()
            )
    return [
        re.sub(r"(?<=[.!?])(?=[A-Z])", " ", "".join(g)) if dst == "en" else "".join(g)
        for g in groups
    ]


def office(blob, ext):
    stream = io.BytesIO(blob)
    with zipfile.ZipFile(stream) as z:
        if (
            len(z.infolist()) > 900
            or sum(i.file_size for i in z.infolist()) > 24 * 1024**2
        ):
            raise ValueError("文档解压后过大")
        if any(i.lower().endswith("vbaproject.bin") for i in z.namelist()):
            raise ValueError("不支持包含宏的文件")
    stream.seek(0)
    if ext == "docx":
        from docx import Document
        from docx.text.paragraph import Paragraph

        doc = Document(stream)
        blocks = [
            Paragraph(p, doc)
            for p in doc.element.body.xpath(".//w:p")
            if not p.xpath(".//w:fldChar|.//w:instrText|.//w:drawing")
        ]
        refs = [p for p in blocks if p.runs and any(c.isalpha() for c in p.text)]
        source = [p.text for p in refs]
    else:
        import openpyxl

        doc = openpyxl.load_workbook(stream, keep_links=False)
        if sum(ws.max_row * ws.max_column for ws in doc.worksheets) > 150000:
            raise ValueError("工作表范围过大")
        refs = [
            cell
            for ws in doc.worksheets
            for row in ws
            for cell in row
            if cell.data_type == "s"
            and isinstance(cell.value, str)
            and any(c.isalpha() for c in cell.value)
        ]
        source = [c.value for c in refs]

    def save(translated):
        for obj, t in zip(refs, translated, strict=True):
            if ext == "docx":
                obj.runs[0].text = t
                for run in obj.runs[1:]:
                    run.text = ""
            else:
                obj.value = t
                obj.data_type = "s"
        out = io.BytesIO()
        doc.save(out)
        return out.getvalue()

    return source, save


def pdftext(blob):
    import pymupdf as pdf

    pdf.TOOLS.mupdf_display_errors(False)
    pdf.TOOLS.mupdf_display_warnings(False)
    with pdf.open(stream=blob, filetype="pdf") as doc:
        if doc.needs_pass or len(doc) > 20:
            raise ValueError("请上传未加密且不超过 20 页的 PDF")
        refs = [
            (i + 1, re.sub(r"\s+", " ", b[4]).strip())
            for i, page in enumerate(doc)
            for b in page.get_text("blocks", sort=True)
            if b[6] == 0 and b[4].strip()
        ]

    def save(translated):
        result = pdf.open()
        font = pdf.Font("cjk")

        def page():
            p = result.new_page(width=595, height=842)
            p.insert_text(
                (40, 39),
                "LINGUA     /     BILINGUAL EDITION                                       "
                + str(len(result)),
                fontname="hebo",
                fontsize=10,
                color=(0.13, 0.29, 0.67),
            )
            p.draw_line((40, 53), (555, 53), color=(0.73, 0.8, 0.94))
            return p, 80

        current, y = page()
        for (pg, orig), target in zip(refs, translated, strict=True):
            if y > 700:
                current, y = page()
            current.insert_text(
                (40, y),
                "P. " + str(pg),
                fontname="hebo",
                fontsize=9,
                color=(0.18, 0.33, 0.7),
            )
            y += 20
            for text, size, col in [
                (orig, 10, (0.32, 0.38, 0.48)),
                (target, 12, (0.06, 0.15, 0.3)),
            ]:
                row = ""
                width = 0
                for word in re.findall(r"[a-zA-Z0-9]{1,30}|.", text) + ["\n"]:
                    n = font.text_length(word, fontsize=size)
                    if width + n > 510 or word == "\n":
                        if y > 797:
                            current, y = page()
                        writer = pdf.TextWriter(current.rect)
                        writer.append((40, y), row, font=font, fontsize=size)
                        writer.write_text(current, color=col)
                        y += size + 6
                        row = ""
                        width = 0
                    row += word
                    width += n
                y += 7
            y += 10
        result.subset_fonts()
        return result.tobytes(garbage=4, deflate=True)

    return [x for _, x in refs], save


def handle(req):
    if req["op"] == "text":
        return {"translated": translate(req["texts"], req["src"], req["dst"])}
    raw = base64.b64decode(req["file"], validate=True)
    ext = req["ext"]
    source, save = pdftext(raw) if ext == "pdf" else office(raw, ext)
    if not source:
        raise ValueError("未找到可翻译文字，扫描版 PDF 请先进行 OCR")
    if len(source) > 80 or sum(map(len, source)) > 6000:
        raise ValueError("请将文档拆分为不超过 80 个文本块、6000 字的文件")
    if req["op"] == "read":
        return {"texts": source}
    return {"file": base64.b64encode(save(req["translated"])).decode("ascii")}


for row in sys.stdin:
    try:
        response = handle(json.loads(row))
    except Exception as exc:
        response = {
            "error": str(exc)
            if isinstance(exc, ValueError)
            and str(exc)[:1]
            and "\u4e00" <= str(exc)[0] <= "\u9fff"
            else "文件无法解析或翻译失败，请检查格式和内容"
        }
    print(json.dumps(response, ensure_ascii=True), flush=True)
