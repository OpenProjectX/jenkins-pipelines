#!/usr/bin/env python3
"""Run Ansible with literal arguments and a private, short-lived vars file."""
import json
import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

options = json.loads(os.environ.pop("PIPELINE_ANSIBLE_OPTIONS"))
variables = options["extraVars"]
for binding in options["bindings"]:
    if binding["varName"]:
        variables[binding["varName"]] = os.environ.pop(binding["envName"])

with TemporaryDirectory(prefix="pipeline-ansible-") as directory:
    variables_file = Path(directory) / "vars.json"
    variables_file.touch(mode=0o600)
    variables_file.write_text(json.dumps(variables), encoding="utf-8")
    command = ["ansible-playbook", "--extra-vars", "@" + str(variables_file)]
    for flag in ("inventory", "limit"):
        if options.get(flag):
            command.append(f"--{flag}={options[flag]}")

    if options["sshKey"]:
        command.extend(["--private-key", os.environ["DEPLOY_KEY"]])
        if os.environ.get("DEPLOY_USER"):
            command.extend(["--user", os.environ["DEPLOY_USER"]])
        if os.environ.get("DEPLOY_PASSPHRASE"):
            # OpenSSH cannot prompt on a CI runner. Load the encrypted key
            # into an agent scoped to this one playbook invocation.
            askpass = Path(directory) / "askpass"
            askpass.write_text('#!/bin/sh\nprintf "%s\\n" "$DEPLOY_PASSPHRASE"\n')
            askpass.chmod(0o700)
            os.environ.update(SSH_ASKPASS=str(askpass), SSH_ASKPASS_REQUIRE="force")
            command = ["ssh-agent", "sh", "-ec", """
                ssh-add "$DEPLOY_KEY" </dev/null
                unset DEPLOY_PASSPHRASE SSH_ASKPASS SSH_ASKPASS_REQUIRE
                exec "$@"
            """, "ansible"] + command

    command.extend(["--", options["playbook"]])
    raise SystemExit(subprocess.run(command).returncode)
