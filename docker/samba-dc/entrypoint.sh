#!/bin/bash
# Provisions a single-DC Samba AD domain on first start, seeds load-test users,
# then runs samba in the foreground.
#
# Provisioning only happens when /var/lib/samba has no sam.ldb, so with persistent volumes a
# restart keeps the existing domain and users; delete the volumes (make clean) to start afresh.
# Environment: REALM, DOMAIN, ADMIN_PASSWORD (required), DNS_FORWARDER, HOST_NAME, plus the
# variables seed-users.py reads (TEST_USER_PASSWORD, SEED_USERS, ROLE_GROUPS, NEST_DEPTH, ...).
set -euo pipefail

REALM="${REALM:-LAB.LOCAL}"
DOMAIN="${DOMAIN:-LAB}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:?ADMIN_PASSWORD must be set}"
# 127.0.0.11 is Docker's embedded DNS server; the Helm chart sets a public resolver instead.
DNS_FORWARDER="${DNS_FORWARDER:-127.0.0.11}"
HOST_NAME="${HOST_NAME:-$(hostname -s)}"

if [ ! -f /var/lib/samba/private/sam.ldb ]; then
  echo "Provisioning ${REALM} (${DOMAIN})..."
  # The Debian package ships a member-server smb.conf, which provisioning refuses to overwrite.
  rm -f /etc/samba/smb.conf
  # RFC 2307 attributes for Unix IDs; Samba's internal DNS. "require strong auth = no" also
  # allows simple binds without TLS (needed for ldap.tls=false); NTLMv1 is refused, NTLMv2 used.
  samba-tool domain provision \
    --use-rfc2307 \
    --realm="${REALM}" \
    --domain="${DOMAIN}" \
    --server-role=dc \
    --host-name="${HOST_NAME}" \
    --dns-backend=SAMBA_INTERNAL \
    --adminpass="${ADMIN_PASSWORD}" \
    --option="dns forwarder = ${DNS_FORWARDER}" \
    --option="ldap server require strong auth = no" \
    --option="ntlm auth = ntlmv2-only" \
    --option="log level = 1"

  # Load tests hammer the same accounts and occasionally send bad passwords:
  # no lockout, expiry or complexity rules in the lab.
  samba-tool domain passwordsettings set \
    --complexity=off --history-length=0 --min-pwd-age=0 --max-pwd-age=0 \
    --account-lockout-threshold=0

  python3 /usr/local/bin/seed-users.py
fi

# Point the in-container Kerberos tools (kinit, klist) at this realm, for debugging.
cp /var/lib/samba/private/krb5.conf /etc/krb5.conf
# Foreground with logs on stdout, as the container's main process (no separate process group).
exec samba --foreground --no-process-group --debug-stdout
