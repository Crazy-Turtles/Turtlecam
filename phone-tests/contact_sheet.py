"""Lay out requested UI screenshots by scene and panel for visual comparison."""
from pathlib import Path
from PIL import Image, ImageDraw
import sys
folder=Path('build/hud')
names='main mode lens resolution fps codec rate color lut assist preview histogram shutter iso focus wb audio general info'.split()
for key in sys.argv[1:]:
    canvas=Image.new('RGB',(960,7*160),(25,27,31))
    draw=ImageDraw.Draw(canvas)
    for i,name in enumerate(names):
        x,y=(i%3)*320,(i//3)*160
        with Image.open(folder/f'{key}-{name}.jpg') as src:
            canvas.paste(src.resize((320,144)),(x,y))
        draw.text((x+4,y+144),name,fill='white')
    canvas.save(folder/f'overview-{key}.jpg',quality=93)
