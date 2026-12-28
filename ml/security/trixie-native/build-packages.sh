#!/usr/bin/env bash
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive

config=$1
out=/out
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
chmod 0755 "$work"
mkdir -p "$out/packages" "$out/provenance"
cp "$config/sources.lock" "$out/provenance/sources.lock"

# Only build tools come from the official Trixie backports repository.
printf '%s\n' 'deb [signed-by=/usr/share/keyrings/debian-archive-keyring.gpg] http://deb.debian.org/debian trixie-backports main' \
  > /etc/apt/sources.list.d/native-build-backports.list
apt-get -o Acquire::Retries=2 update
apt-get install -y --no-install-recommends build-essential curl dpkg-dev fakeroot
apt-get -t trixie-backports install -y --no-install-recommends \
  debhelper=14.5~bpo13+1 dh-debputy=0.1.93~bpo13+1
useradd --create-home pkgbuild

# Verify the pinned sources against Debian's signed archive index. This entry
# only exposes source metadata. Expiry is disabled for this timestamped archive
# alone; its signature and the locked SHA-256 values are still checked.
source_list=/etc/apt/sources.list.d/native-source-verification.list
printf '%s\n' 'deb-src [check-valid-until=no signed-by=/usr/share/keyrings/debian-archive-keyring.gpg] https://snapshot.debian.org/archive/debian/20261213T090000Z/ sid main' > "$source_list"
cp "$source_list" "$out/provenance/source-archive.list"
apt-get -o Acquire::Retries=2 update
for package in util-linux sqlite3 acl; do
  apt-cache showsrc --only-source "$package" > "$out/provenance/$package.Sources"
done
rm "$source_list"

while read -r sha url; do
  filename=${url##*/}
  package=${filename%%_*}
  mkdir -p "$work/$package"
  awk -v sha="$sha" -v filename="$filename" '
    $1 == sha && $3 == filename { found = 1 }
    END { exit !found }
  ' "$out/provenance/$package.Sources" || {
    printf 'Pinned source is missing from the signed Debian archive index: %s\n' "$filename" >&2
    exit 1
  }
  curl --fail --silent --show-error --location --retry 3 --max-time 120 "$url" -o "$work/$package/$filename"
  printf '%s  %s\n' "$sha" "$work/$package/$filename" | sha256sum --check -
done < "$config/sources.lock"

for package in util-linux sqlite3 acl; do
  source_package=("$work/$package/"*.dsc)
  test "${#source_package[@]}" -eq 1
  dpkg-source -x "${source_package[0]}" "$work/$package/source"
done

# BuildKit may block personality() without the Docker marker the upstream
# setarch test checks. Keep the rest of the upstream suite enabled.
if ! result=$(LC_ALL=C runuser -u pkgbuild -- setarch "$(uname -m)" -R /bin/true 2>&1) &&
   [[ "$result" == *'Operation not permitted'* ]]; then
  test_options="$work/util-linux/source/tests/Makemodule.am"
  grep -qx 'TESTS_OPTIONS = --nonroot --show-diff --verbose --parallel=1' "$test_options"
  sed -i '/^TESTS_OPTIONS = /s|$| --exclude=setarch/setarch|' "$test_options"
  printf '%s\n' 'util-linux: setarch/setarch excluded because the build sandbox denies personality()' \
    | tee "$out/provenance/test-environment-limitations.txt"
fi

# The released SQLite core is built with its normal Tcl 8.6 build path.
# Reuse that path for the unshipped Tcl binding instead of importing Tcl 9.1.
sqlite_debian="$work/sqlite3/source/debian"
grep -q 'tcl8.6-dev, tcl9.1-dev,' "$sqlite_debian/control"
grep -qx 'TCLV_SECONDARY = 9.1' "$sqlite_debian/rules"
sed -i 's/tcl8.6-dev, tcl9.1-dev,/tcl8.6-dev,/' "$sqlite_debian/control"
sed -i 's/^TCLV_SECONDARY = 9.1$/TCLV_SECONDARY = $(TCLV_PRIMARY)/; s/for v in $(TCLV_PRIMARY) $(TCLV_SECONDARY)/for v in $(sort $(TCLV_PRIMARY) $(TCLV_SECONDARY))/' "$sqlite_debian/rules"

apt-get build-dep -y --no-install-recommends "$work/util-linux/source" "$work/sqlite3/source" "$work/acl/source"
dpkg-query -W -f='${binary:Package}\t${Version}\n' | sort > "$out/provenance/builder-packages.tsv"

for package in util-linux sqlite3 acl; do
  (
    cd "$work/$package/source"
    version=$(dpkg-parsechangelog --show-field Version)
    {
      printf '%s (%s~teamai13+1) trixie; urgency=medium\n\n' "$package" "$version"
      printf '  * Rebuild the checksum-pinned Debian source for the Team AI Trixie runtime.\n\n'
      printf ' -- Team AI Orchestrator <packages@teamai.invalid>  Sun, 13 Dec 2026 00:00:00 +0000\n\n'
      cat debian/changelog
    } > debian/changelog.native
    mv debian/changelog.native debian/changelog
    chown -R pkgbuild:pkgbuild "$work/$package"
    runuser -u pkgbuild -- dpkg-buildpackage -B -us -uc -j2
  )
  cp "$work/$package/"*.buildinfo "$out/provenance/"
done

for deb in "$work"/*/*.deb; do
  name=$(dpkg-deb --field "$deb" Package)
  case "$name" in
    bsdutils|libacl1|libblkid1|liblastlog2-2|libmount1|libsmartcols1|libsqlite3-0|libuuid1|login|util-linux)
      cp "$deb" "$out/packages/"
      dpkg-deb --show "$deb" >> "$out/provenance/runtime-packages.tsv"
      ;;
  esac
done
test "$(wc -l < "$out/provenance/runtime-packages.tsv")" -eq 10
sort -o "$out/provenance/runtime-packages.tsv" "$out/provenance/runtime-packages.tsv"
(cd "$out/packages" && sha256sum ./*.deb) > "$out/provenance/packages.sha256"
