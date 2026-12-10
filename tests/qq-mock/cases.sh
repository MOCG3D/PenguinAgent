#!/bin/bash
# 用例注入工具：./cases.sh case1|case2|case4|自定义JSON文件
case "$1" in
  case1) cat > /workspace/servers/qqmock/events/e1.json <<'EOF'
{"t":"GROUP_AT_MESSAGE_CREATE","d":{"id":"MOCKMSGCASE1","group_open_id":"GROUPMOCK01","author":{"id":"USERMOCK01","member_openid":"USERMOCK01"},"content":"/帮助","timestamp":"2026-12-11T00:00:00Z"}}
EOF
  ;;
  case2) cat > /workspace/servers/qqmock/events/e2.json <<'EOF'
{"t":"GROUP_AT_MESSAGE_CREATE","d":{"id":"MOCKMSGCASE2","group_open_id":"GROUPMOCK01","author":{"id":"USERMOCK01","member_openid":"USERMOCK01"},"content":"/查在线","timestamp":"2026-12-11T00:00:00Z"}}
EOF
  ;;
  case4) cat > /workspace/servers/qqmock/events/e4.json <<'EOF'
{"t":"GROUP_AT_MESSAGE_CREATE","d":{"id":"MOCKMSGCASE4","group_open_id":"GROUPMOCK01","author":{"id":"USERMOCK01","member_openid":"USERMOCK01"},"content":"/这个命令不存在xyz","timestamp":"2026-12-11T00:00:00Z"}}
EOF
  ;;
  *) cp "$1" /workspace/servers/qqmock/events/custom.json ;;
esac
echo "已注入 $1"
