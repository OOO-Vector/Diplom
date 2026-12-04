from pathlib import Path
import re,sys
from html import escape
from reportlab.lib import colors
from reportlab.lib.styles import getSampleStyleSheet,ParagraphStyle
from reportlab.lib.units import mm
from reportlab.platypus import SimpleDocTemplate,Paragraph,Spacer,Table,TableStyle
from reportlab.graphics.shapes import Drawing,Rect,String,Line,Polygon
BASE=Path(__file__).resolve().parent
styles=getSampleStyleSheet();styles.add(ParagraphStyle("BodyA",fontName="Helvetica",fontSize=9.4,leading=14,spaceAfter=7));styles.add(ParagraphStyle("CellA",parent=styles["BodyA"],fontSize=8,leading=11,spaceAfter=0));styles.add(ParagraphStyle("CodeA",fontName="Courier",fontSize=7.1,leading=10,backColor=colors.HexColor("#EFF4F7"),borderPadding=6,spaceAfter=8));styles["Title"].fontSize=23;styles["Title"].leading=28;styles["Heading2"].textColor=colors.HexColor("#087E8B");styles["Heading2"].fontSize=14;styles["Heading2"].spaceBefore=14;styles["Heading2"].keepWithNext=True
styles["BodyA"].allowWidows=0
styles["BodyA"].allowOrphans=0
def inline(s):
 links=[]
 def repl(m):
  label,target=m.groups()
  if not target.startswith("https://"):
   target="https://github.com/OOO-Vector/Diplom/tree/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/expertise/analytics/submission/"+target
  links.append('<a href="'+escape(target,quote=True)+'" color="#087E8B">'+escape(label)+'</a>');return "TOKEN"+str(len(links)-1)+"END"
 s=re.sub(r"\[([^\]]+)\]\(([^)]+)\)",repl,s);s=escape(s);s=re.sub(r"\*\*(.+?)\*\*",r"<b>\1</b>",s);s=re.sub(r"`([^`]+)`",r'<font name="Courier" size="8">\1</font>',s)
 for i,v in enumerate(links):s=s.replace("TOKEN"+str(i)+"END",v)
 return s
def diagram():
 d=Drawing(480,150)
 names=[("Application action",0),("PostgreSQL journal",120),("Analytics processor",240),("REST / SSE to React",360)]
 for name,x in names:
  d.add(Rect(x,70,110,45,rx=5,ry=5,fillColor=colors.HexColor("#E8F2F4"),strokeColor=colors.HexColor("#087E8B")))
  words=name.split();d.add(String(x+55,94,words[0],fontName="Helvetica",fontSize=8,textAnchor="middle"));d.add(String(x+55,82," ".join(words[1:]),fontName="Helvetica",fontSize=8,textAnchor="middle"))
  if x:d.add(Line(x-10,92,x,92,strokeColor=colors.HexColor("#087E8B")))
 d.add(String(240,45,"Transactional capture  ->  durable facts/revision  ->  full authorized snapshot",fontName="Helvetica-Oblique",fontSize=8,textAnchor="middle"))
 d.add(String(240,30,"Reconnect sends full reset; notifications are backed by journal scans.",fontName="Helvetica-Oblique",fontSize=8,textAnchor="middle"));return d
def footer(c,doc):
 c.saveState();c.setFont("Helvetica",8);c.drawString(18*mm,12*mm,"Team AI Orchestrator | Real-time Analytics | 4 December 2026");c.drawRightString(192*mm,12*mm,str(doc.page));c.restoreState()
lines=(BASE/"REAL_TIME_ANALYTICS_REPORT.md").read_text(encoding="utf-8").splitlines();story=[];i=0
while i<len(lines):
 line=lines[i]
 if not line.strip():i+=1;continue
 if line.startswith("```"):
  kind=line[3:];block=[];i+=1
  while i<len(lines) and not lines[i].startswith("```"):block.append(lines[i]);i+=1
  if kind=="mermaid":
   if not globals().get("diagram_rendered",False):
    story.append(diagram());diagram_rendered=True
   else:
    story.append(Paragraph("Sequence: authorized REST/SSE subscription; producer commit; transactional journal capture; projection commit; full update; reconnect with cursor; full reset.",styles["BodyA"]))
  else:story.append(Paragraph("<br/>".join(escape(x).replace(" ","&#160;") for x in block),styles["CodeA"]))
  i+=1;continue
 if line.startswith("| "):
  rows=[]
  while i<len(lines) and lines[i].startswith("| "):
   parts=[x.strip() for x in lines[i].strip().strip("|").split("|")]
   if not all(re.fullmatch(r"[:\- ]+",x) for x in parts):rows.append([Paragraph(inline(x),styles["CellA"]) for x in parts])
   i+=1
  n=len(rows[0]);t=Table(rows,colWidths=[174*mm/n]*n,repeatRows=1);t.setStyle(TableStyle([("BACKGROUND",(0,0),(-1,0),colors.HexColor("#DCECF0")),("VALIGN",(0,0),(-1,-1),"TOP"),("ROWBACKGROUNDS",(0,1),(-1,-1),[colors.white,colors.HexColor("#F6F9FB")]),("BOTTOMPADDING",(0,0),(-1,-1),7)]));story.extend([t,Spacer(1,8)]);continue
 if line.startswith("# "):story.append(Paragraph(inline(line[2:]),styles["Title"]));i+=1;continue
 if line.startswith("## "):story.append(Paragraph(inline(line[3:]),styles["Heading2"]));i+=1;continue
 para=[line];i+=1
 while i<len(lines) and lines[i].strip() and not lines[i].startswith(("#","| ","```")):para.append(lines[i]);i+=1
 story.append(Paragraph(inline(" ".join(para)),styles["BodyA"]))
out=BASE/"REAL_TIME_ANALYTICS_REPORT.pdf";doc=SimpleDocTemplate(str(out),pagesize=(210*mm,297*mm),rightMargin=18*mm,leftMargin=18*mm,topMargin=17*mm,bottomMargin=22*mm,title="Real-time Analytics University Report");doc.build(story,onFirstPage=footer,onLaterPages=footer);print(out)
if len(sys.argv)>1:
 import pymupdf
 dest=Path(sys.argv[1]);dest.mkdir(parents=True,exist_ok=True);pdf=pymupdf.open(out)
 for n,page in enumerate(pdf,1):page.get_pixmap(matrix=pymupdf.Matrix(1.2,1.2)).save(dest/f"page-{n:02}.png")
 print("pages",len(pdf))
