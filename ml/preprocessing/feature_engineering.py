"""Frozen EXP-15 feature preprocessing."""

import re

import numpy as np

import pandas as pd


def extract_scope(text):
    text = str(text).strip().lower()

    match = re.search(
        r"applicability:\s*(.*?)\.?$",
        text
    )

    if match:
        scope = match.group(1)
        mapping = {
            "north deployment": {"north"},
            "south deployment": {"south"},
            "both north and south deployments": {
                "north", "south"
            }
        }

        if scope in mapping:
            return "deployment", mapping[scope]

    match = re.search(
        r"scope:\s*(.*?)\s+in the\s+(.*?)\s+installation\.?$",
        text
    )

    if match:
        return "installation", {
            (match.group(1), match.group(2))
        }

    return None, None


def scope_features(a, b, context):
    type_a, scope_a = extract_scope(a)
    type_b, scope_b = extract_scope(b)

    context = str(context).lower()

    independent = (
        "independent deployments" in context
        or "independent policy" in context
    )

    known = (
        scope_a is not None
        and scope_b is not None
        and type_a == type_b
        and independent
    )

    if not known:
        return [0, 0, 0, 0, 0, 0]

    intersection = scope_a & scope_b
    union = scope_a | scope_b

    return [
        1,
        int(scope_a == scope_b),
        int(bool(intersection)),
        int(not intersection),
        len(intersection) / len(union),
        int(
            scope_a < scope_b
            or scope_b < scope_a
        )
    ]


def build_scope_features(df):
    return np.asarray([
        scope_features(
            row.decision_a,
            row.decision_b,
            row.project_context
        )
        for row in df.itertuples(index=False)
    ], dtype=np.float32)


def clean_decision(text):
    text = str(text).strip()

    if extract_scope(text)[0] is not None:
        text = re.sub(
            r"\s*(?:Applicability|Scope):\s*.*$",
            "",
            text,
            flags=re.IGNORECASE
        )

    return text.strip()


def clean_pairs(df):
    return [
        (
            clean_decision(row.decision_a),
            clean_decision(row.decision_b)
        )
        for row in df.itertuples(index=False)
    ]


def interaction_features15(nli, scope):

    assert nli.shape[1] == 6
    assert scope.shape[1] == 6
    assert len(nli) == len(scope)

    ab = nli[:, :3]
    ba = nli[:, 3:6]

    mean = (ab + ba) / 2
    minimum = np.minimum(ab, ba)
    maximum = np.maximum(ab, ba)
    difference = np.abs(ab - ba)

    symmetric = np.concatenate([
        mean,
        minimum,
        maximum,
        difference,
        ab * ba
    ], axis=1)

    interactions = (
        mean[:, :, None]
        * scope[:, None, :]
    ).reshape(len(nli), -1)

    return np.concatenate([
        symmetric,
        interactions
    ], axis=1).astype(np.float32)


def reverse(a): return np.concatenate([a[:,1536:3072],a[:,:1536],a[:,3072:]],axis=1)
