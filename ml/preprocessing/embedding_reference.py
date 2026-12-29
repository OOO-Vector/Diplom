"""Offline reference for the proposed text serialization and approved pair feature order.
This module is not a production inference implementation or an embedding client.
"""
import hashlib
import json
import math
from pathlib import Path

CONTRACT = json.loads((Path(__file__).resolve().parent / 'embedding_contract.json').read_text(encoding='utf-8'))
DIM = CONTRACT['embeddingDimensions']


def clean(text):
    if not isinstance(text, str) or not text.strip():
        raise ValueError('expected nonempty text')
    return text.replace('\r\n', '\n').replace('\r', '\n').strip()


def embedding_texts(row):
    """Use exactly the two decisions and context; labels and metadata are excluded."""
    ctx = clean(row['project_context'])
    return tuple(CONTRACT['inputTemplate'].format(project_context=ctx, decision=clean(row[k]))
                 for k in ('decision_a', 'decision_b'))


def cache_key(text):
    envelope = json.dumps([CONTRACT['embeddingModel'], DIM, text], ensure_ascii=False,
                          separators=(',', ':'))
    return hashlib.sha256(envelope.encode('utf-8')).hexdigest()


def features(a, b):
    """Reference pair-6145-v1 calculation, before any train-fitted preprocessing."""
    def checked(v):
        if len(v) != DIM:
            raise ValueError('wrong dimensions')
        if any(isinstance(x, bool) or not isinstance(x, (int, float)) for x in v):
            raise ValueError('expected numeric coordinates')
        v = [float(x) for x in v]
        if not all(math.isfinite(x) for x in v):
            raise ValueError('nonfinite coordinates')
        n = math.hypot(*v)
        if n == 0 or not math.isfinite(n):
            raise ValueError('invalid vector norm')
        return v, n
    a, na = checked(a)
    b, nb = checked(b)
    cosine = max(-1.0, min(1.0, math.fsum((x/na)*(y/nb) for x,y in zip(a,b))))
    out = a + b + [abs(x-y) for x,y in zip(a,b)] + [x*y for x,y in zip(a,b)] + [cosine]
    if not all(math.isfinite(x) for x in out):
        raise ValueError('nonfinite derived features')
    return out
