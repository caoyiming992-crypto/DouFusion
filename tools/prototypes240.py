"""Paired text directions, projected once at build time with each model's own text tower."""
import numpy as np
from pathlib import Path

def paired_anchors(project):
    for row in Path(__file__).with_name('pairs240.txt').read_text('utf8').splitlines():
        name,*phrases=row.split('|')
        literal=name.startswith('*')
        name=name.lstrip('*')
        variants=('',) if literal or name in ('wild','cat','dog','elastic','legs','bend','bendAlt','slip','cup','mealPlus') else (
            '', 'a woman wearing ', 'a fashion photo of a woman wearing ', 'a person wearing ')
        mean=np.mean([project(prefix+phrase) for prefix in variants for phrase in phrases],axis=0)
        yield ('~'+name).encode('utf8')+b'\n', (mean/np.linalg.norm(mean)).astype('>f4').tobytes()
