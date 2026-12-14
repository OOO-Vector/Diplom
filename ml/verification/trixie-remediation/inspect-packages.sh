#!/bin/sh
set -eu

printf '%s\n' 'deb [signed-by=/usr/share/keyrings/debian-archive-keyring.gpg] http://deb.debian.org/debian trixie-backports main' \
    > /etc/apt/sources.list.d/verification-backports.list
apt-get -o Acquire::Retries=2 update
for release in /var/lib/apt/lists/*InRelease; do
    grep -E '^(Origin|Suite|Codename|Date|Valid-Until):' "$release"
done
apt-cache policy debhelper debputy dh-sequence-zz-debputy-rrr tcl9.1-dev tcl8.6-dev libsystemd-dev

for package in bsdutils libblkid1 liblastlog2-2 libmount1 libsmartcols1 libuuid1 login util-linux mount libsqlite3-0 libacl1 \
               libncursesw6 libtinfo6 ncurses-base ncurses-bin systemd systemd-homed libsystemd0 libudev1 perl perl-base perl-modules-5.40; do
    printf '\n### %s\n' "$package"
    apt-cache policy "$package"
    apt-cache rdepends --installed "$package"
    if dpkg-query -W -f='${db:Status-Status}' "$package" 2>/dev/null | grep -qx installed; then
        dpkg-query -L "$package"
        apt-get -s purge "$package" || printf 'Removal simulation rejected for %s\n' "$package"
    fi
done

printf '\n### File ownership and mode\n'
for path in /usr/bin/mount /usr/bin/umount /usr/bin/findmnt /usr/bin/nsenter /usr/bin/sqlite3 /usr/bin/setfacl /usr/bin/getfacl \
            /usr/lib/x86_64-linux-gnu/libmount.so.1 /usr/lib/x86_64-linux-gnu/libsqlite3.so.0 /usr/lib/x86_64-linux-gnu/libacl.so.1; do
    if test -e "$path"; then
        stat -Lc '%a %u:%g %n' "$path"
        dpkg-query -S "$path" || dpkg-query -S "$(readlink -f "$path")"
    else
        printf 'absent %s\n' "$path"
    fi
done
printf '\n### Security-relevant ownership and diversions\n'
for path in /usr/bin/infocmp /usr/bin/nsenter /usr/bin/homectl /usr/lib/systemd/systemd-homed \
            /usr/lib/systemd/system/systemd-homed.service '/usr/share/perl/*/Archive/Tar.pm'; do
    dpkg-query -S "$path" || test "$?" -eq 1
done
dpkg-divert --list
printf '\n### Retained OS library linkage\n'
for library in libncursesw.so.6 libtinfo.so.6 libsystemd.so.0 libudev.so.1; do
    path="/usr/lib/x86_64-linux-gnu/$library"
    test -f "$path"
    stat -Lc '%a %u:%g %n' "$path"
    ldd "$path"
done
find /usr/bin /usr/sbin -xdev -type f -perm /6000 -printf '%m %u:%g %p\n' | sort
