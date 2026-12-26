"""构造冒烟测试的「电脑版」数据:
1. 用 pypdf 从仓库测试 PDF 取前几页作原文;reportlab 生成同样页数的中文译文;PIL 画封面。
2. interop-check init / add-book / add-glossary 写入原版数据库。
3. sqlite3 把占位文件换成真实 PDF、改书名、加术语表。
用法: python prepare_pc.py <base目录>
"""
import hashlib
import json
import os
import sqlite3
import subprocess
import sys

from pypdf import PdfReader, PdfWriter
from PIL import Image, ImageDraw, ImageFont
from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import UnicodeCIDFont
from reportlab.pdfgen import canvas

BASE = os.path.abspath(sys.argv[1])
EXE = os.environ.get("RETAINPDF_INTEROP_EXE", r"D:\retain-pdf\cargo-target\debug\interop-check.exe")
SOURCE = os.environ.get("RETAINPDF_SOURCE_PDF", r"D:\retain-pdf\retain-pdf-src\tests\fixtures\pdfs\babeldoc-10p.pdf")
PC = os.path.join(BASE, "pc")
TITLE = "BabelDoc 论文翻译示例"
PAGES = 3


def run(*args):
    result = subprocess.run([EXE, *args], capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        raise SystemExit("interop-check failed: %s\n%s" % (args, result.stdout + result.stderr))
    print(" ".join(args[:2]), "->", result.stdout.strip()[:200])


def main():
    os.makedirs(PC, exist_ok=True)
    reader = PdfReader(SOURCE)
    writer = PdfWriter()
    for index in range(PAGES):
        writer.add_page(reader.pages[index])
    source_path = os.path.join(BASE, "source.pdf")
    with open(source_path, "wb") as handle:
        writer.write(handle)
    with open(source_path, "rb") as handle:
        data = handle.read()
    document_id = hashlib.sha256(data).hexdigest()
    upload_id = "20261226090000-abc001"
    job_id = "20261226090100-abc002"
    print("document_id:", document_id)

    translated_path = os.path.join(BASE, "translated.pdf")
    pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))
    paper = canvas.Canvas(translated_path, pagesize=A4)
    width, height = A4
    lines = [
        ("BabelDoc:保留排版的论文翻译", 22),
        ("", 12),
        ("摘要", 16),
        ("本文介绍了一种保留原始排版结构的 PDF 论文翻译方法。", 12),
        ("系统在翻译前先做版面分析,把公式、图表与正文分离,", 12),
        ("再逐段翻译并把译文排回原来的位置。", 12),
        ("", 12),
        ("1. 引言", 16),
        ("学术文献的阅读常常受语言限制。机器翻译可以帮忙,", 12),
        ("但普通翻译工具会破坏公式和图表的排版。", 12),
        ("RetainPDF 的目标是:翻译之后,版式与原文一致。", 12),
    ]
    for page in range(PAGES):
        y = height - 80
        paper.setFont("STSong-Light", 10)
        paper.drawString(width - 90, 40, "第 %d 页 / 共 %d 页" % (page + 1, PAGES))
        for text, size in lines:
            if not text:
                y -= size
                continue
            paper.setFont("STSong-Light", size)
            paper.drawString(60, y, "%s(第 %d 页)" % (text, page + 1) if size >= 16 else text)
            y -= size + 10
        paper.showPage()
    paper.save()

    thumb_path = os.path.join(BASE, "thumbnail.jpg")
    image = Image.new("RGB", (420, 594), "#1f3a5f")
    draw = ImageDraw.Draw(image)
    font_big = ImageFont.truetype(r"C:\Windows\Fonts\msyh.ttc", 34)
    font_small = ImageFont.truetype(r"C:\Windows\Fonts\msyh.ttc", 20)
    draw.rectangle([24, 24, 396, 570], outline="#d9b45b", width=3)
    draw.text((48, 90), "BabelDoc", font=font_big, fill="#ffffff")
    draw.text((48, 150), "论文翻译示例", font=font_big, fill="#d9b45b")
    draw.text((48, 240), "RetainPDF 冒烟测试", font=font_small, fill="#cccccc")
    draw.text((48, 520), "3 页 · 已翻译", font=font_small, fill="#cccccc")
    image.save(thumb_path, quality=90)

    run("init", PC)
    run("add-book", PC, document_id, job_id, upload_id, "succeeded")
    run("add-glossary", PC, "20261226090200-abc003")

    def replace(relative, src):
        target = os.path.join(PC, relative)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(src, "rb") as handle:
            payload = handle.read()
        with open(target, "wb") as handle:
            handle.write(payload)
        return len(payload)

    source_bytes = replace("uploads/%s/book.pdf" % upload_id, source_path)
    replace("jobs/%s/source/book.pdf" % job_id, source_path)
    replace("jobs/%s/rendered/book-translated.pdf" % job_id, translated_path)
    replace("documents/%s/thumbnail.jpg" % document_id, thumb_path)

    db = sqlite3.connect(os.path.join(PC, "db", "jobs.db"))
    db.execute("PRAGMA foreign_keys=ON")
    db.execute(
        "UPDATE documents SET title=?, source_filename='babeldoc-sample.pdf', page_count=?, bytes=?, updated_at='2026-12-26T09:05:00Z' WHERE document_id=?",
        (TITLE, PAGES, source_bytes, document_id),
    )
    db.execute(
        "UPDATE uploads SET filename='babeldoc-sample.pdf', page_count=?, bytes=? WHERE upload_id=?",
        (PAGES, source_bytes, upload_id),
    )
    db.execute(
        "UPDATE glossaries SET name='论文术语', entries_json=?, updated_at='2026-12-26T09:05:00Z' WHERE glossary_id='20261226090200-abc003'",
        (json.dumps([
            {"source": "layout", "target": "版面", "note": "排版结构", "level": "", "match_mode": "", "context": ""},
            {"source": "typesetting", "target": "排版", "note": "", "level": "", "match_mode": "", "context": ""},
            {"source": "abstract", "target": "摘要", "note": "", "level": "", "match_mode": "", "context": ""},
        ], ensure_ascii=False),),
    )
    db.commit()
    db.close()
    with open(os.path.join(BASE, "ids.json"), "w", encoding="utf-8") as handle:
        json.dump({"document_id": document_id, "job_id": job_id, "upload_id": upload_id, "title": TITLE}, handle, ensure_ascii=False)
    print("PC ready:", PC)


if __name__ == "__main__":
    main()
