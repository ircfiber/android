"""Authorize a Codemagic main build or a beta tag that still points to main."""

import os
import re
import subprocess


BETA_TAG = re.compile(r'beta-[A-Za-z0-9][A-Za-z0-9._-]*')


def _git(*args):
    # Keep repository authentication, not signing keys or store credentials.
    env = {k: v for k, v in os.environ.items()
           if k in ('HOME', 'USER', 'PATH', 'TMPDIR', 'XDG_CONFIG_HOME') or k.startswith(('GIT_', 'SSH_'))}
    env['GIT_TERMINAL_PROMPT'] = '0'
    result = subprocess.run(['git', *args], env=env, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=45)
    if result.returncode:
        raise SystemExit('Cannot verify the release commit against origin')
    return result.stdout.strip()


def beta_tag():
    source = os.getenv('CM_TRIGGER_SOURCE')
    tag = os.getenv('CM_TAG', '')
    if os.getenv('CM_PULL_REQUEST') != 'false':
        raise SystemExit('Pull requests cannot publish beta builds')
    manual = source == 'api' and os.getenv('CM_BRANCH') == 'main' and not tag
    if not manual and not (source == 'webhook' and BETA_TAG.fullmatch(tag)):
        raise SystemExit('Expected a manual main build or a beta-* tag webhook')

    main = 'refs/heads/main'
    wanted = [main]
    if tag:
        ref = 'refs/tags/' + tag
        wanted.extend((ref, ref + '^{}'))  # Annotated tags also have a peeled commit.
    head = _git('rev-parse', '--verify', 'HEAD^{commit}')
    remote = _git('ls-remote', '--exit-code', 'origin', *wanted)
    refs = {name: sha for sha, name in (line.split('\t') for line in remote.splitlines())}
    if refs.get(main) != head:
        raise SystemExit('The release commit is not the current main tip')
    if tag and refs.get(ref + '^{}', refs.get(ref)) != head:
        raise SystemExit('The release tag is missing or no longer points to this commit')
    return tag or None


if __name__ == '__main__':
    print(beta_tag() or 'manual')
