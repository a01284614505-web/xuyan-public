package me.rerere.rikkahub.data.rp

/** Inserted into the private QuickJS closure. Expanded values never become executable commands. */
internal val tavernCommandsJs = """
  const scalar = v => v == null ? '' : typeof v === 'object' ? stringify(v) : String(v);
  const substitute = text => {
    text = String(text);
    if (text.length > 65536) fail('宏输入过长');
    let remaining = 65536;
    return text.replace(/\{\{\s*([a-z]+)(?:::(?!\s*})\s*([^{}]{1,256}?))?\s*\}\}/gi, (token, name, arg) => {
      name = name.toLowerCase();
      let value;
      if (arg !== undefined) {
        if (name !== 'getvar' && name !== 'getglobalvar') return token;
        value = scalar(get(variables[name === 'getvar' ? 'chat' : 'global'], arg.trim(), ''));
      } else switch (name) {
        case 'char': value=input.characterName; break;
        case 'user': value=input.userName; break;
        case 'lastmessageid': value=String(last()); break;
        case 'currentmessageid': value=String(getCurrentMessageId()); break;
        case 'lastmessage': value=last()<0?'':rowAt(-1).message; break;
        case 'lastusermessage':
        case 'lastcharmessage': {
          const role=name==='lastusermessage'?'user':'assistant';
          const row=input.messages.slice().reverse().find(r=>r.role===role);
          if(!row && input.messages.length!==input.totalMessages) fail('历史消息超出本次读取预算');
          value=row?.message ?? '';
          break;
        }
        case 'newline': value='\n'; break;
        default: return token;
      }
      if ((remaining-=value.length)<0) fail('宏展开过长');
      return value;
    });
  };
  let replyIndex;
  const triggerSlash = command => {
    if (typeof command!=='string' || command.length>4096 || /[|\x00-\x1f]|{:|:}/.test(command))
      fail('仅支持单条本地命令');
    const line=command.trim();
    const qr=/^\/qr +(\d{1,3})$/i.exec(line);
    if(qr) {
      if(!dispatchingButton || replyIndex!==undefined || Number(qr[1])>=input.replyCount)
        fail('仅按钮可选取一条已启用的快捷回复草稿');
      replyIndex=Number(qr[1]);
      return '';
    }
    const m=/^\/(get|set|inc|dec|flush)(global)?var +(.+)$/i.exec(line);
    if(!m) fail('Slash 命令');
    const op=m[1].toLowerCase(), opt={type:m[2]?'global':'chat'};
    const pair=op==='set' ? /^key=([^ ]+) +(.+)$/i.exec(m[3]) : null;
    if(op==='set' && (!pair || /^\w+=/.test(pair[2]))) fail('setvar 参数');
    const k=key(pair?pair[1]:m[3]);
    if(!/^[\w\u0080-\uffff-]+$/.test(k)) fail('命令变量名');
    const obj=getVariables(opt), value=own(obj,k)?obj[k]:'';
    if(op==='get') return scalar(value);
    if(op==='flush') { delete obj[k]; replaceVariables(obj,opt); return ''; }
    if(op==='set') obj[k]=substitute(pair[2]);
    else {
      const n=Number(value);
      if(!Number.isFinite(n)) fail('命令需要数值');
      obj[k]=n+(op==='inc'?1:-1);
    }
    replaceVariables(obj,opt);
    return scalar(obj[k]);
  };
""".trimIndent()
