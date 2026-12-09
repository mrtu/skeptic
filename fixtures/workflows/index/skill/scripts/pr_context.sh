#!/bin/sh
# A stand-in for the skill's pr_context.sh for the index job tests (WF-4): PR 101 of make-repo.sh, open, on master.
# --json prints the snapshot JSON, anything else a Markdown line. It calls neither gh nor git.
case " $* " in
  *" --json "*)
    cat <<'EOF'
{"pr": 101, "title": "Add subtract", "author": "test-author", "state": "OPEN",
 "url": "https://github.com/netspringio/netspring/pull/101", "base_ref": "master",
 "ci": [], "review_threads": [], "linear_ids": [], "stack": {"down": []}}
EOF
    ;;
  *)
    echo "# PR 101 - Add subtract"
    ;;
esac
