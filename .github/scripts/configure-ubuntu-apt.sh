#!/bin/sh
set -eu

# Prefer the CI mirror, retaining the runner's Ubuntu sources for APT failover.
mirror=${1:-}
case "$mirror" in
  '') exit 0 ;;
  https://mirrors.edge.kernel.org/ubuntu) ;;
  *) echo "Unsupported Ubuntu mirror: $mirror" >&2; exit 1 ;;
esac

apt_dir=${TPV_APT_CONFIG_DIR:-/etc/apt}
# AWS-hosted runners can add a regional EC2 Ubuntu mirror to this list.
ubuntu_uri='https?://(([[:alnum:]-]+\.)?(ec2\.)?archive|security)\.ubuntu\.com/ubuntu/?'
mirror_uri='mirror\+file:/etc/apt/apt-mirrors(-security)?\.txt'
ci_uri='mirror\+file:/etc/apt/tpv-ci-[[:alnum:].-]+\.txt'

found=0
for source in "$apt_dir/sources.list" "$apt_dir"/sources.list.d/*.list "$apt_dir"/sources.list.d/*.sources; do
  [ -f "$source" ] || continue
  uris=$(sed '/^[[:space:]]*#/d' "$source" | tr -s '[:space:]' '\n' |
    grep -Ex "($ubuntu_uri|$mirror_uri|$ci_uri)" | sort -u)
  for uri in $uris; do
    case "$uri" in
    mirror+file:/etc/apt/tpv-ci-*)
      [ -s "$apt_dir/${uri##*/}" ] || { echo "Missing CI mirror list: $uri" >&2; exit 1; }
      found=1
      continue
      ;;
    mirror+file:*)
      list="$apt_dir/${uri##*/}"
      [ -s "$list" ] || { echo "Missing Ubuntu mirror list: $list" >&2; exit 1; }
      if grep -Ev "^[[:space:]]*($ubuntu_uri([[:space:]].*)?|#.*)?$" "$list" | grep -q .; then
        echo "Unexpected repository in $list" >&2
        exit 1
      fi
      name="tpv-ci-${uri##*/}"
      { printf '%s\tpriority:1\n' "$mirror"; cat "$list"; } > "$apt_dir/$name"
      ;;
    *)
      host=${uri#*://}
      name="tpv-ci-${uri%%:*}-${host%%/*}.txt"
      printf '%s\tpriority:1\n%s\n' "$mirror" "$uri" > "$apt_dir/$name"
      ;;
    esac
    pattern=$(printf '%s' "$uri" | sed 's/[.+]/\\&/g')
    sed -E -i "s#(^|[[:space:]])${pattern}([[:space:]]|\$)#\\1mirror+file:/etc/apt/${name}\\2#g" "$source"
    found=1
  done
done
[ "$found" -eq 1 ] || { echo 'No supported Ubuntu apt sources found' >&2; exit 1; }

cat > "$apt_dir/apt.conf.d/80-ci-downloads" <<'EOF'
Acquire::Retries "3";
Acquire::http::Timeout "30";
Acquire::https::Timeout "30";
APT::Update::Error-Mode "any";
EOF
