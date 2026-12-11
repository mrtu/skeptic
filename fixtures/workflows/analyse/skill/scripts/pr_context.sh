#!/bin/sh
# A stand-in for the skill's pr_context.sh for the analyse job test (WF-5): PR 102 of make-repo.sh, open, on master.
# --json prints the snapshot JSON, anything else a Markdown line. It calls neither gh nor git.
case " $* " in
  *" --json "*)
    cat <<'JSON'
{"pr": 102, "title": "Subtract on update", "author": "test-author", "state": "OPEN",
 "url": "https://github.com/netspringio/netspring/pull/102", "base_ref": "master",
 "ci": [], "review_threads": [], "linear_ids": [], "stack": {"down": []}}
JSON
    ;;
  *)
    echo "# PR 102 - Subtract on update"
    ;;
esac
