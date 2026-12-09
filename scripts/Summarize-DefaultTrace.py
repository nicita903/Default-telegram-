"""Summarize app CPU scheduling and graphics slices without exporting trace contents."""

import argparse
from contextlib import redirect_stdout
import json
import sys

from perfetto.trace_processor import TraceProcessor


THREADS = """
SELECT CASE WHEN thread.is_main_thread THEN 'Main'
            WHEN thread.name = 'RenderThread' THEN 'RenderThread'
            ELSE 'Other app threads' END AS thread_group,
       ROUND(SUM(sched.dur) / 1000000.0, 2) AS cpu_ms
FROM sched
JOIN thread USING (utid)
JOIN process USING (upid)
WHERE process.name = 'com.vector.messenger' AND sched.dur > 0
GROUP BY thread_group ORDER BY cpu_ms DESC
"""

SLICES = """
SELECT CASE WHEN thread.is_main_thread THEN 'Main' ELSE 'RenderThread' END AS thread_group,
       CASE WHEN slice.name GLOB '*doFrame*' THEN 'doFrame'
            WHEN slice.name GLOB '*DrawFrame*' THEN 'DrawFrame'
            WHEN slice.name GLOB '*measure*' THEN 'measure'
            ELSE 'upload' END AS operation,
       COUNT(*) AS slices, ROUND(AVG(slice.dur) / 1000000.0, 3) AS average_wall_ms,
       ROUND(MAX(slice.dur) / 1000000.0, 3) AS max_wall_ms
FROM slice
JOIN thread_track ON slice.track_id = thread_track.id
JOIN thread USING (utid)
JOIN process USING (upid)
WHERE process.name = 'com.vector.messenger' AND slice.dur > 0
 AND (thread.is_main_thread OR thread.name = 'RenderThread')
 AND (slice.name GLOB '*doFrame*' OR slice.name GLOB '*DrawFrame*'
      OR slice.name GLOB '*measure*' OR slice.name GLOB '*upload*')
GROUP BY thread_group, operation
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace")
    args = parser.parse_args()
    # Perfetto may print its binary download notice on first use.
    with redirect_stdout(sys.stderr), TraceProcessor(trace=args.trace) as trace:
        results = {
            "thread_cpu": [vars(row) for row in trace.query(THREADS)],
            "graphics_slices": [vars(row) for row in trace.query(SLICES)],
        }
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main()
