"""Reproduce the archived scores and benchmark the pinned runtime without contacting OpenAI."""
import argparse
import csv
import io
import json
import platform
from pathlib import Path
import statistics
import time

import numpy as np

from import_frozen import verified_archive
from model_identity import THRESHOLD
from runtime import open_predictor, production_predictor


def load_split(bundle, split):
    rows = list(csv.DictReader(io.StringIO(bundle.read(f"evaluation/{split}_predictions.csv").decode("utf-8"))))
    with np.load(io.BytesIO(bundle.read(f"evaluation/features/{split}_raw.npz")), allow_pickle=False) as stored:
        raw = stored["features"]
        ids = stored["ids"].tolist()
    with np.load(io.BytesIO(bundle.read(f"evaluation/features/{split}_nli.npz")), allow_pickle=False) as stored:
        nli = stored["ab"]
        assert stored["ids"].tolist()==ids
    ordered = {r["id"]:r for r in rows}
    return raw,nli,[ordered[i] for i in ids]


def benchmark(action,warmup,samples):
    for _ in range(warmup):
        action()
    timings=[]
    for _ in range(samples):
        start=time.perf_counter_ns()
        action()
        timings.append((time.perf_counter_ns()-start)/1_000_000)
    return {"warmup":warmup,"samples":samples,"p50_ms":float(np.percentile(timings,50)),
            "p95_ms":float(np.percentile(timings,95)),"mean_ms":statistics.mean(timings)}


def verify(archive,with_nli):
    root=Path(__file__).resolve().parent
    predictor=production_predictor(root) if with_nli else open_predictor(root)
    from preprocessing import embedding_reference, feature_engineering
    output={"platform":platform.platform(),"python":platform.python_version(),"runtime_threads":1,"splits":{}}
    if Path("/proc/cpuinfo").exists():
        for line in Path("/proc/cpuinfo").read_text().splitlines():
            if line.startswith("model name"):
                output["cpu"]=line.split(":",1)[1].strip()
                break
    bundle,_=verified_archive(archive)
    with bundle:
        for split in ("test","challenge"):
            raw,nli,rows=load_split(bundle,split)
            scope=np.asarray([feature_engineering.scope_features(r["decision_a"],r["decision_b"],r["project_context"])
                              for r in rows],dtype=np.float32)
            scores=predictor.predict_precomputed(raw,nli,scope)
            expected=np.array([float(r["model_score"]) for r in rows])
            # Archived parity differences were <= 2.4e-7. Allow modest CPU/BLAS drift.
            np.testing.assert_allclose(scores,expected,rtol=0,atol=2e-6)
            np.testing.assert_array_equal(scores>=THRESHOLD,expected>=THRESHOLD)
            rev_raw=feature_engineering.reverse(raw)
            rev_nli=np.concatenate([nli[:,3:],nli[:,:3]],axis=1)
            reverse=predictor.predict_precomputed(rev_raw,rev_nli,scope)
            np.testing.assert_allclose(scores,reverse,rtol=0,atol=5e-7)
            output["splits"][split]={"samples":len(rows),"max_score_difference":float(max(abs(scores-expected))),
                "symmetry_max_difference":float(max(abs(scores-reverse))),"classes_agree":True}
        row=rows[0]
        a,b,context=row["decision_a"],row["decision_b"],row["project_context"]
        derived=embedding_reference.features(raw[0,:1536].tolist(),raw[0,1536:3072].tolist())
        np.testing.assert_allclose(derived,raw[0],rtol=0,atol=1e-6)
        ab=predictor.transform(raw[:1],nli[:1],scope[:1])
        ba=predictor.transform(rev_raw[:1],rev_nli[:1],scope[:1])
        assert ab.shape==ba.shape==(1,301)
        output["base_and_final_dimensions"]=[raw.shape[1],ab.shape[1]]
        output["onnx_only"]=benchmark(lambda:predictor.session.run(["conflict_score"],
            {"features_ab":ab,"features_ba":ba}),5,100)
        if with_nli:
            # Compare actual pinned NLI outputs against archived held-out NLI rows.
            diffs=[]
            actual_scores=[]
            for i, example in enumerate(rows[:8]):
                ea,eb,ctx=example["decision_a"],example["decision_b"],example["project_context"]
                real=predictor.calculate_nli(ea,eb)
                diffs.append(float(np.max(abs(real-nli[i:i+1]))))
                actual=predictor.predict_precomputed(raw[i:i+1],real,scope[i:i+1])[0]
                actual_scores.append(float(abs(actual-expected[i])))
                np.testing.assert_allclose(real,nli[i:i+1],rtol=0,atol=3e-5)
                np.testing.assert_allclose(actual,expected[i],rtol=0,atol=1e-5)
                assert (actual>=THRESHOLD)==(expected[i]>=THRESHOLD)
            output["pinned_nli_parity"]={"samples":len(diffs),"max_feature_difference":max(diffs),
                                         "max_score_difference":max(actual_scores)}
            output["nli_only"]=benchmark(lambda:predictor.calculate_nli(a,b),3,20)
            output["full_local"]=benchmark(lambda:predictor.predict(a,b,context,raw[0,:1536],raw[0,1536:3072]),3,20)
    return output


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive",type=Path)
    parser.add_argument("--with-nli",action="store_true")
    args=parser.parse_args()
    print(json.dumps(verify(args.archive,args.with_nli),indent=2))
