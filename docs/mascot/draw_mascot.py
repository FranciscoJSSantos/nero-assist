"""Nero mascot v4 — original chubby bird with attitude (smug half-lidded eyes,
waving wing, headphones). Usage: python draw4.py out.png [--no-shadow]"""
import sys, math
from PIL import Image, ImageDraw, ImageFilter, ImageChops

SS = 4; W = 1024 * SS
def P(*v): return [int(x * SS) for x in v]
img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
def D(): return ImageDraw.Draw(img)
def layer(): return Image.new("RGBA", (W, W), (0, 0, 0, 0))
def soft(fn, blur):
    l = layer(); fn(ImageDraw.Draw(l)); img.alpha_composite(l.filter(ImageFilter.GaussianBlur(blur * SS)))

BLUE = (44, 92, 206, 255); BLUE_D = (30, 64, 160, 255); BLUE_L = (96, 150, 250, 255)
BELLY = (250, 244, 232, 255); BELLY_S = (220, 208, 188, 255)
BEAK = (255, 178, 52, 255); BEAK_D = (226, 128, 26, 255); FEET = (232, 140, 60, 255)
INK = (20, 24, 48, 255); BAND = (34, 40, 76, 255); CUP = (236, 72, 92, 255); CUP_D = (184, 44, 66, 255)
WHITE = (255, 255, 255, 255); O = 9

def rotated_ellipse(box, angle, pivot, fill, outline=INK, width=O):
    l = layer(); ImageDraw.Draw(l).ellipse(P(*box), fill=fill, outline=outline, width=width * SS)
    l = l.rotate(angle, center=tuple(P(*pivot)), resample=Image.BICUBIC)
    img.alpha_composite(l)

if "--no-shadow" not in sys.argv:
    soft(lambda g: g.ellipse(P(270, 920, 754, 968), fill=(0, 0, 0, 70)), 12)

# cauda em leque, inclinada para trás
for a, dy in ((28, -40), (10, 0), (-8, 40)):
    rotated_ellipse((740, 640 + dy, 930, 720 + dy), a, (760, 680 + dy), BLUE_D)

# asa esquerda (repousando atrás do corpo)
rotated_ellipse((130, 560, 300, 820), -12, (215, 690), BLUE_D)

# corpo gordinho
d = D(); d.ellipse(P(180, 330, 844, 935), fill=BLUE, outline=INK, width=O * SS)
# barriga
d.ellipse(P(290, 560, 734, 925), fill=BELLY, outline=BELLY_S, width=4 * SS)
# penugem da barriga (riscos leves)
for x, y in ((400, 760), (470, 820), (560, 790), (630, 850), (440, 870)):
    d.line(P(x, y, x + 14, y - 22, x + 26, y), fill=BELLY_S, width=5 * SS, joint="curve")

# pezinhos de 3 dedos (sentado)
for cx in (420, 604):
    for dx in (-30, 0, 30):
        d.rounded_rectangle(P(cx + dx - 16, 880, cx + dx + 16, 950), radius=16 * SS, fill=FEET, outline=INK, width=6 * SS)

# "colar" de penas: semicírculos que a cabeça cobre por cima
for x in range(318, 706, 58):
    d.ellipse(P(x, 572, x + 70, 650), fill=BLUE, outline=INK, width=6 * SS)
# cabeça grande sobreposta (contorno só na parte de cima)
d.ellipse(P(214, 150, 810, 640), fill=BLUE)
d.arc(P(214, 150, 810, 640), start=140, end=40, fill=INK, width=O * SS)
soft(lambda g: g.ellipse(P(300, 200, 520, 330), fill=(255, 255, 255, 55)), 20)
d = D()

# fone: arco + topete atrevido por cima
d.arc(P(196, 120, 828, 760), start=198, end=342, fill=INK, width=46 * SS)
d.arc(P(196, 120, 828, 760), start=198, end=342, fill=BAND, width=30 * SS)
for box, a, pv in (((470, 60, 540, 190), 18, (505, 175)),
                   ((515, 40, 590, 185), -14, (550, 175)),
                   ((560, 85, 620, 190), -38, (585, 180))):
    rotated_ellipse(box, a, pv, BLUE_L)
d = D()
for (x0, x1) in ((160, 262), (762, 864)):
    d.rounded_rectangle(P(x0, 330, x1, 500), radius=44 * SS, fill=CUP, outline=INK, width=O * SS)
    d.rounded_rectangle(P(x0 + 22, 356, x1 - 22, 474), radius=26 * SS, fill=CUP_D)
# microfone
d.line(P(808, 495, 770, 585, 650, 600), fill=INK, width=16 * SS, joint="curve")
d.line(P(808, 495, 770, 585, 650, 600), fill=BAND, width=8 * SS, joint="curve")
d.ellipse(P(620, 578, 666, 624), fill=CUP, outline=INK, width=5 * SS)

# olhos semicerrados (pálpebra = cor da cabeça) — esquerdo mais fechado, direito levantado
def eye(cx, cy, rx, ry, lid_y0, lid_y1, look=14):
    box = (cx - rx, cy - ry, cx + rx, cy + ry)
    l = layer(); g = ImageDraw.Draw(l)
    g.ellipse(P(*box), fill=WHITE)
    g.ellipse(P(cx - 34 + look, cy - 30, cx + 34 + look, cy + 46), fill=INK)
    g.ellipse(P(cx - 18 + look, cy - 18, cx + 2 + look, cy + 2), fill=WHITE)
    g.polygon(P(box[0] - 5, box[1] - 5, box[2] + 5, box[1] - 5, box[2] + 5, lid_y1, box[0] - 5, lid_y0), fill=BLUE)
    m = layer(); ImageDraw.Draw(m).ellipse(P(*box), fill=WHITE)
    l.putalpha(ImageChops.multiply(l.getchannel("A"), m.getchannel("A")))
    img.alpha_composite(l)
    g = D(); g.ellipse(P(*box), outline=INK, width=O * SS)
    def xs(y):  # intersecção da linha da pálpebra com a elipse
        t = max(-1, min(1, (y - cy) / ry)); return rx * math.sqrt(1 - t * t)
    g.line(P(cx - xs(lid_y0) + 3, lid_y0, cx + xs(lid_y1) - 3, lid_y1), fill=INK, width=12 * SS)
eye(400, 430, 80, 74, 418, 404)
eye(624, 422, 80, 80, 380, 392)

d = D()
# sobrancelhas: esquerda baixa e reta, direita arqueada pra cima (cara de "deixa comigo")
d.line(P(318, 360, 470, 372), fill=INK, width=15 * SS)
d.arc(P(548, 270, 700, 360), start=200, end=330, fill=INK, width=15 * SS)

# bochechas
soft(lambda g: [g.ellipse(P(cx - 40, 500, cx + 40, 544), fill=(255, 140, 150, 160)) for cx in (300, 724)], 6)
d = D()

# bico largo e achatado com sorriso de canto
d.polygon(P(470, 520, 590, 512, 524, 566), fill=BEAK_D, outline=INK, width=7 * SS)
d.polygon(P(430, 500, 606, 490, 526, 542), fill=BEAK, outline=INK, width=7 * SS)
d.arc(P(560, 470, 626, 530), start=40, end=120, fill=INK, width=6 * SS)
img.resize((1024, 1024), Image.LANCZOS).save(sys.argv[1])
