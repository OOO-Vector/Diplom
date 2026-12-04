"""Render the consolidated Markdown as a paginated, linked academic PDF.

Dependencies: reportlab, pymupdf (only for --preview).
Usage: python tools/render_report.py [--preview OUTPUT_DIRECTORY]
The Markdown remains authoritative. Local links resolve to the submission branch.
"""
import argparse
from html import escape
from pathlib import Path
import re

from reportlab.lib import colors
from reportlab.lib.enums import TA_CENTER
from reportlab.lib.styles import getSampleStyleSheet, ParagraphStyle
from reportlab.lib.units import mm
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer, Table, TableStyle, KeepTogether
from reportlab.graphics.shapes import Drawing, Rect, String, Line, Polygon

BASE = Path(__file__).resolve().parents[1]
REPO = BASE.parents[3]
LINK_REF = "develop"
INK = colors.HexColor("#172D45")
TEAL = colors.HexColor("#087E8B")
styles = getSampleStyleSheet()
styles.add(ParagraphStyle("BodyAcademic", fontName="Helvetica", fontSize=9.4, leading=14,
                          textColor=INK, spaceAfter=7))
styles.add(ParagraphStyle("CellAcademic", parent=styles["BodyAcademic"], fontSize=8, leading=11, spaceAfter=0))
styles.add(ParagraphStyle("CodeAcademic", fontName="Courier", fontSize=7.2, leading=10,
                          backColor=colors.HexColor("#EFF4F7"), borderPadding=7, spaceAfter=9))
styles["Title"].textColor = INK
styles["Title"].fontSize = 25
styles["Title"].leading = 30
styles["Title"].spaceAfter = 15
styles["Heading2"].textColor = TEAL
styles["Heading2"].fontSize = 14
styles["Heading2"].leading = 19
styles["Heading2"].spaceBefore = 15
styles["Heading2"].spaceAfter = 8
styles["Heading2"].keepWithNext = True


def inline(text):
    tokens = []
    def link(match):
        label, target = match.groups()
        if not target.startswith(("http://", "https://")):
            path, _, anchor = target.partition("#")
            relative = (BASE / path).resolve().relative_to(REPO).as_posix()
            target = f"https://github.com/OOO-Vector/Diplom/blob/{LINK_REF}/{relative}"
            if anchor:
                target += "#" + anchor
        tokens.append('<a href="' + escape(target, quote=True) + '" color="#087E8B">' + escape(label) + '</a>')
        return f"LINKTOKEN{len(tokens)-1}END"
    text = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", link, text)
    text = escape(text)
    text = re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", text)
    text = re.sub(r"`([^`]+)`", r'<font name="Courier" size="8">\1</font>', text)
    for i, token in enumerate(tokens):
        text = text.replace(f"LINKTOKEN{i}END", token)
    return text


def architecture():
    d = Drawing(480, 315)
    def box(x, y, w, lines, fill="#EFF4F7"):
        d.add(Rect(x, y, w, 38, rx=5, ry=5, fillColor=colors.HexColor(fill), strokeColor=TEAL))
        for i, line in enumerate(lines):
            d.add(String(x+w/2, y+24-i*12, line, fontName="Helvetica", fontSize=8.5, textAnchor="middle", fillColor=INK))
    def arrow(x1, y1, x2, y2):
        d.add(Line(x1, y1, x2, y2, strokeColor=TEAL))
        if x1 == x2:
            d.add(Polygon([x2,y2,x2-3,y2+6,x2+3,y2+6],fillColor=TEAL,strokeColor=TEAL))
        else:
            sign=1 if x2>x1 else -1
            d.add(Polygon([x2,y2,x2-sign*6,y2-3,x2-sign*6,y2+3],fillColor=TEAL,strokeColor=TEAL))
    box(140,275,200,["Authorized reviewer / private IAP", "Frontend + Caddy ingress"])
    box(140,215,200,["Spring MVC REST / SSE", "Core authorization + module services"])
    box(140,155,200,["Durable operations + fenced worker", "Registered domain handlers"])
    box(0,155,115,["PostgreSQL 16", "+ pgvector"])
    box(365,215,115,["Prometheus / Grafana", "Loki / Tempo"])
    box(365,155,115,["Local Alertmanager", "No external receiver"])
    box(0,80,140,["Outbound OpenAI", "Provider budgets / validation"])
    box(170,80,140,["Private FastAPI", "Frozen inference runtime"])
    box(340,80,140,["GitHub App API", "Live integration unverified"])
    arrow(240,275,240,253); arrow(240,215,240,193)
    arrow(140,174,115,174); arrow(340,234,365,234); arrow(420,215,420,193)
    for x in (70,240,410):
        d.add(Line(240,155,240,137,strokeColor=TEAL));d.add(Line(70,137,410,137,strokeColor=TEAL));arrow(x,137,x,118)
    d.add(String(240,48,"Logical topology; optional monitoring evidence is historical CI scope.",fontName="Helvetica-Oblique",fontSize=8,textAnchor="middle",fillColor=INK))
    d.add(String(240,32,"No public ingress or complete cross-service trace claim.",fontName="Helvetica-Oblique",fontSize=8,textAnchor="middle",fillColor=INK))
    return d


def footer(canvas, doc):
    canvas.saveState()
    canvas.setStrokeColor(colors.HexColor("#C9D7DF"))
    canvas.line(18*mm, 16*mm, 192*mm, 16*mm)
    canvas.setFont("Helvetica", 8)
    canvas.setFillColor(INK)
    canvas.drawString(18*mm, 11*mm, "Team AI Orchestrator | Backend expertise | 4 December 2026")
    canvas.drawRightString(192*mm, 11*mm, str(doc.page))
    canvas.restoreState()


def render():
    lines = (BASE / "BACKEND_EXPERTISE_REPORT.md").read_text(encoding="utf-8").splitlines()
    story = []
    i = 0
    while i < len(lines):
        line = lines[i]
        if not line.strip():
            i += 1
            continue
        if line.startswith("```"):
            kind=line[3:]; block=[];i+=1
            while i<len(lines) and not lines[i].startswith("```"):
                block.append(lines[i]);i+=1
            if kind=="mermaid":
                story.append(architecture())
            else:
                # Paragraph wraps long commands without clipping the printable area.
                story.append(Paragraph("<br/>".join(escape(x).replace(" ", "&#160;") for x in block),styles["CodeAcademic"]))
            i+=1;continue
        if line.startswith("| "):
            rows=[]
            while i<len(lines) and lines[i].startswith("| "):
                parts=[x.strip() for x in lines[i].strip().strip("|").split("|")]
                if not all(re.fullmatch(r"[:\- ]+",x) for x in parts):
                    rows.append([Paragraph(inline(x),styles["CellAcademic"]) for x in parts])
                i+=1
            n=len(rows[0]); width=174*mm
            ratios={3:[.26,.42,.32],4:[.21,.26,.26,.27]}.get(n,[1/n]*n)
            table=Table(rows,colWidths=[width*r for r in ratios],repeatRows=1,hAlign="LEFT")
            table.setStyle(TableStyle([("BACKGROUND",(0,0),(-1,0),colors.HexColor("#DCECF0")),
                ("VALIGN",(0,0),(-1,-1),"TOP"),("LEFTPADDING",(0,0),(-1,-1),7),
                ("RIGHTPADDING",(0,0),(-1,-1),7),("TOPPADDING",(0,0),(-1,-1),7),
                ("BOTTOMPADDING",(0,0),(-1,-1),7),("LINEBELOW",(0,0),(-1,-1),.3,colors.HexColor("#CDDCE3")),
                ("ROWBACKGROUNDS",(0,1),(-1,-1),[colors.white,colors.HexColor("#F6F9FB")])]))
            story.extend([table,Spacer(1,9)]);continue
        if line.startswith("# "):
            story.append(Paragraph(inline(line[2:]),styles["Title"]));i+=1;continue
        if line.startswith("## "):
            story.append(Paragraph(inline(line[3:]),styles["Heading2"]));i+=1;continue
        paragraph=[line];i+=1
        while i<len(lines) and lines[i].strip() and not lines[i].startswith(("#","| ","```")) and not re.match(r"^\d+\. ", lines[i]):
            paragraph.append(lines[i]);i+=1
        story.append(Paragraph(inline(" ".join(paragraph)),styles["BodyAcademic"]))
    output=BASE/"BACKEND_EXPERTISE_REPORT.pdf"
    doc=SimpleDocTemplate(str(output),pagesize=(210*mm,297*mm),rightMargin=18*mm,leftMargin=18*mm,
                          topMargin=17*mm,bottomMargin=23*mm,title="Backend Expertise - Team AI Orchestrator",
                          author="Team AI Orchestrator",subject="University submission: implementation and evidence")
    doc.build(story,onFirstPage=footer,onLaterPages=footer)
    return output


if __name__ == "__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--preview",type=Path)
    parser.add_argument("--link-ref",default=LINK_REF,help="Repository ref for rendered links to local files.")
    args=parser.parse_args()
    LINK_REF = args.link_ref
    output=render();print(output)
    if args.preview:
        import pymupdf
        args.preview.mkdir(parents=True,exist_ok=True)
        pdf=pymupdf.open(output)
        for number,page in enumerate(pdf,1):
            page.get_pixmap(matrix=pymupdf.Matrix(1.2,1.2)).save(args.preview/f"page-{number:02}.png")
        print(f"Rendered {len(pdf)} pages for visual review")
