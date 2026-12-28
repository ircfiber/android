"""Reserve one release number across direct downloads and store builds."""

import argparse
import base64
import json
import os
import re
import subprocess
from urllib.error import HTTPError
from urllib.request import Request, urlopen


COUNTERS = 'https://api.github.com/repos/ircfiber/build-numbers/contents/'
LIMITS = {'ios': 9999, 'macos': 9999, 'android': 2_100_000_000}


def _token():
    token = os.environ.pop('BUILD_NUMBERS_TOKEN', None)
    if not token and not os.environ.get('CM_BUILD_ID'):
        token = subprocess.check_output(['gh', 'auth', 'token', '--hostname', 'github.com'], text=True).strip()
    if not token:
        raise SystemExit('Missing build_numbers credential')
    return token


def _request(platform, token, update=None):
    request = Request(COUNTERS + platform, headers={
        'Authorization': 'Bearer ' + token,
        'Accept': 'application/vnd.github+json',
        'Content-Type': 'application/json',
        'Cache-Control': 'no-cache',
    }, method='GET' if update is None else 'PUT',
        data=None if update is None else json.dumps(update).encode())
    with urlopen(request, timeout=20) as response:
        return json.load(response)


def _next(platform, floor, token):
    limit = LIMITS[platform]
    current = _request(platform, token)
    raw = base64.b64decode(current['content'])
    if not re.fullmatch(rb'[1-9][0-9]*\n', raw) or type(floor) is not int or floor < 0:
        raise SystemExit(f'Invalid {platform} counter or release floor')
    number = max(int(raw), floor) + 1
    if number > limit:
        raise SystemExit(f'{platform} build number would exceed {limit}')
    return number, current['sha']


def peek(platform, *, floor=0):
    """Preview for exact manual approvals. This does not lock the number."""
    return _next(platform, floor, _token())[0]


def reserve(platform, channel, *, floor=0, expected=0, beta_tag=None):
    token = _token()
    if beta_tag is not None:
        from beta_release import BETA_TAG
        if not BETA_TAG.fullmatch(beta_tag) or beta_tag != os.getenv('CM_TAG'):
            raise SystemExit('Invalid beta reservation')
        # Create only (no SHA): duplicate deliveries cannot authorize another upload.
        try:
            _request(f'tags/{platform}/{beta_tag}', token, {
                'message': f'Claim {platform} {beta_tag}',
                'content': base64.b64encode((os.environ['CM_BUILD_ID'] + '\n').encode()).decode(),
            })
        except HTTPError as error:
            if error.code in (409, 422):
                raise SystemExit('Beta tag already claimed or in conflict; use a new tag') from error
            raise
    for _ in range(8):
        number, sha = _next(platform, floor, token)
        if expected != 0 and expected != number:
            raise SystemExit(f'Expected {platform} build {expected}, next is {number}. Check the approval again.')
        # GitHub accepts the update only while this file still has the SHA we read.
        # A failed/abandoned build spends its number; never roll the counter back.
        try:
            _request(platform, token, {
                'message': f'Reserve {platform} build {number} ({channel})',
                'sha': sha,
                'content': base64.b64encode(f'{number}\n'.encode()).decode(),
            })
        except HTTPError as error:
            if error.code != 409:
                raise
            continue
        return number
    raise SystemExit(f'Concurrent {platform} reservations did not settle; no build started')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=LIMITS)
    parser.add_argument('channel', help='Release channel or peek for a read-only preview')
    parser.add_argument('--floor', type=int, default=0)
    parser.add_argument('--expected', type=int, default=0)
    parser.add_argument('--beta-tag')
    args = parser.parse_args()
    if args.channel == 'peek':
        print(peek(args.platform, floor=args.floor))
    else:
        print(reserve(args.platform, args.channel, floor=args.floor, expected=args.expected, beta_tag=args.beta_tag))
