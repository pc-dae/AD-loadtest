# Samba 4 Active Directory domain controller for the lab (Docker Compose and the Helm chart).
# Debian's packages are used as-is: the domain is provisioned at first start by entrypoint.sh,
# not at build time, so the realm, passwords and seed sizes come from the environment.
FROM debian:trixie-slim

ENV DEBIAN_FRONTEND=noninteractive
# samba-ad-dc/samba-ad-provision: the AD DC and samba-tool provisioning; python3-samba: the SamDB
# bindings seed-users.py uses; krb5-user, smbclient, ldb-tools, dnsutils, procps: for debugging
# inside the container.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      samba samba-ad-dc samba-ad-provision winbind krb5-user smbclient ldb-tools \
      python3-samba dnsutils procps \
 && rm -rf /var/lib/apt/lists/*

COPY entrypoint.sh seed-users.py /usr/local/bin/
RUN chmod +x /usr/local/bin/entrypoint.sh

# DNS, Kerberos, LDAP, SMB, kpasswd, LDAPS and the global catalogue (plain and TLS).
EXPOSE 53 53/udp 88 88/udp 389 445 464 636 3268 3269
# The domain database and the generated smb.conf: keep both to keep the domain across restarts.
VOLUME ["/var/lib/samba", "/etc/samba"]
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
