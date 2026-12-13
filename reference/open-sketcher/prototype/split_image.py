"""Experimental line-component grouping. Results are not semantic drawing lessons."""
import argparse
from collections import deque
from pathlib import Path
from PIL import Image, ImageOps

W, H = 160, 128

def split_image(path, destination, steps=4, threshold=150):
    if not 1 <= steps <= 8 or not 1 <= threshold <= 254:
        raise ValueError('steps must be 1..8 and threshold 1..254')
    with Image.open(path) as source:
        source = ImageOps.exif_transpose(source).convert('L')
        source.thumbnail((W - 8, H - 8), Image.Resampling.LANCZOS)
        canvas = Image.new('L', (W, H), 255)
        canvas.paste(source, ((W-source.width)//2, (H-source.height)//2))
    pixels = canvas.load()
    ink = {(x,y) for y in range(H) for x in range(W) if pixels[x,y] < threshold}
    if not ink:
        raise ValueError('No dark pixels found; try a different threshold or image')
    components = []
    while ink:
        start = ink.pop(); queue = deque([start]); component = [start]
        while queue:
            x,y = queue.popleft()
            for dx in (-1,0,1):
                for dy in (-1,0,1):
                    neighbor = (x+dx,y+dy)
                    if (dx or dy) and neighbor in ink:
                        ink.remove(neighbor); queue.append(neighbor); component.append(neighbor)
        components.append(component)
    components.sort(key=lambda c:(-len(c), min(y for x,y in c), min(x for x,y in c)))
    count=min(steps,len(components))
    groups=[[] for _ in range(count)]
    # Largest first; distribute by component count. Touching shapes remain together.
    for i,c in enumerate(components): groups[min(i*count//len(components),count-1)].extend(c)
    out=Path(destination); out.mkdir(parents=True,exist_ok=True)
    # Clear previous generated step files only; otherwise stale steps could be mistaken for this image.
    for old in out.glob('step-[0-9][0-9].png'): old.unlink()
    frame=Image.new('RGB',(W,H),'white'); draw=frame.load()
    for i,group in enumerate(groups,1):
        for x,y in group: draw[x,y]=(0,0,0)
        frame.save(out/f'step-{i:02}.png')
    print(f'{len(components)} connected components -> {count} cumulative steps; inspect them before use.')
    if len(components) < steps or len(components[0]) > sum(map(len,components))*0.7:
        print('Warning: one large connected shape may make these steps unhelpful.')
    return count

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('image',type=Path); p.add_argument('output',type=Path)
    p.add_argument('--steps',type=int,default=4); p.add_argument('--threshold',type=int,default=150)
    a=p.parse_args(); split_image(a.image,a.output,a.steps,a.threshold)
