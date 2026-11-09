import pug from 'pug-lexer';
import { extract as vueExtract } from './vue.mjs';

// Only source scanners execute. No subject compiler, includes, filters or render hooks.
const copied=(start,end)=>({kind:'SOURCE',start,end});
const synthetic=text=>({kind:'SYNTHETIC',text,reason_code:'TEMPLATE_GRAMMAR_ONLY'});
function program(source,parts,role='COMPOSITE_PROGRAM') {
  const slices=parts.filter(p=>p.kind==='SOURCE'&&p.end>p.start);
  if(!slices.length)return undefined;
  return {tag:'script',role,start:slices[0].start,end:slices.at(-1).end,parts,admitted:true};
}
function browsers(source,interpolation) {
  const blocks=[];
  for(const m of source.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)) {
    const start=m.index+m[0].indexOf('>')+1,end=start+m[2].length;
    const unsupported=/\bsrc\s*=|\btype\s*=\s*['"](?!text\/javascript|application\/javascript|module)/i.test(m[1])||interpolation.test(m[2]);
    blocks.push({tag:'script',role:'BROWSER_SCRIPT',start,end,admitted:!unsupported,reason:unsupported?'EXTERNAL_TYPED_OR_INTERPOLATED_BROWSER_SCRIPT':'LITERAL_BROWSER_SCRIPT'});
  }
  return blocks;
}
function ejs(source) {
  const blocks=[],parts=[],errors=[];let cursor=0;
  while(cursor<source.length) {
    const start=source.indexOf('<%',cursor);
    if(start<0)break;
    if(source[start+2]==='%'){cursor=start+3;continue;}
    const close=source.indexOf('%>',start+2);
    if(close<0){blocks.push({tag:'other',role:'OTHER',start,end:source.length,admitted:false,reason:'UNCLOSED_EJS_DELIMITER'});errors.push('UNCLOSED_EJS_DELIMITER');break;}
    if(parts.length&&source.slice(cursor,start).trim())parts.push(synthetic(';\n'));
    const flag=source[start+2],a=start+(['=','-','#','_'].includes(flag)?3:2),b=['-','_'].includes(source[close-1])?close-1:close;
    if(flag==='#')blocks.push({tag:'other',role:'OTHER',start:a,end:b,admitted:false,reason:'EJS_COMMENT'});
    else if(/^\s*include[ \t]+\.{1,2}\/[A-Za-z0-9_./-]+\s*$/.test(source.slice(a,b))) {
      // Legacy literal include directives belong to the template host grammar.
      // Preserve their region without inventing a JavaScript include() call.
      blocks.push({tag:'include',role:'OTHER',start:a,end:b,admitted:false,reason:'EJS_LEGACY_LITERAL_INCLUDE_HOST_UNINTERPRETED'});
    } else {
      blocks.push({tag:'fragment',role:'SERVER_FRAGMENT',start:a,end:b,admitted:false,reason:'GROUPED_IN_COHERENT_SERVER_PROGRAM'});
      if(flag==='='||flag==='-')parts.push(synthetic('void ('),copied(a,b),synthetic(');\n'));
      else parts.push(copied(a,b),synthetic('\n'));
    }
    cursor=close+2;
  }
  const server=program(source,parts);if(server)blocks.push(server);
  blocks.push(...browsers(source,/<%/));
  blocks.push({tag:'template',role:'MARKUP',start:0,end:source.length,admitted:false,reason:'EJS_MARKUP_AND_HOST_LOCALS_UNINTERPRETED'});
  return {blocks,errors};
}
function pugExtract(source) {
  // The lexer normalizes newlines; translate every normalized boundary back to original UTF-16.
  let normalized='',boundaries=[source.charCodeAt(0)===0xfeff?1:0];
  for(let i=boundaries[0];i<source.length;i++) {
    if(source[i]==='\r'){normalized+='\n';if(source[i+1]==='\n')i++;}
    else normalized+=source[i];
    boundaries.push(i+1);
  }
  const starts=[0];for(let i=0;i<normalized.length;i++)if(normalized[i]==='\n')starts.push(i+1);
  const lexer=new pug.Lexer(source,{}),original=pug.Lexer.prototype.isExpression;let validations=0,validationMs=0;
  pug.Lexer.prototype.isExpression=function(expression){const t=performance.now();validations++;try{return original.call(this,expression);}finally{validationMs+=performance.now()-t;}};
  let tokens,errors=[];try{tokens=lexer.getTokens();}catch(e){tokens=lexer.tokens;errors.push(e.message);}finally{pug.Lexer.prototype.isExpression=original;}
  const blocks=[];
  for(const token of tokens) {
    if(!['code','interpolated-code','interpolation','attribute','if','else-if','while','case','when','each'].includes(token.type))continue;
    const value=token.type==='each'?token.code:token.val;
    if(typeof value!=='string'||!value.trim())continue;
    const a=starts[token.loc.start.line-1]+token.loc.start.column-1;
    const end=token.loc.end?starts[token.loc.end.line-1]+token.loc.end.column-1:normalized.indexOf('\n',a)<0?normalized.length:normalized.indexOf('\n',a);
    // The token may repeat its value in an attribute/loop name before the expression.
    const found=normalized.lastIndexOf(value,end-value.length);
    if(found<a||found+value.length>end){errors.push('PUG_TOKEN_SOURCE_BOUNDARY:'+token.type);continue;}
    const start=boundaries[found],stop=boundaries[found+value.length];
    const code=token.type==='code'&&!token.buffer;
    const parts=code?[copied(start,stop),synthetic('\n')]:[synthetic('void ('),copied(start,stop),synthetic(');\n')];
    // Each lexical expression is independent; indentation does not invent a JavaScript scope.
    blocks.push({...program(source,parts,'TEMPLATE_EXPRESSION'),reason:'PUG_'+token.type.toUpperCase()+'_HOST_SCOPE_UNCERTAIN'});
  }
  blocks.push({tag:'template',role:'MARKUP',start:0,end:source.length,admitted:false,reason:'PUG_MARKUP_INCLUDES_FILTERS_AND_HOST_SCOPE_UNINTERPRETED'});
  return {blocks,errors,lexer_validations:validations,lexer_validation_us:Math.round(validationMs*1000)};
}
function dust(source) {
  const blocks=browsers(source,/\{[>#\^@!]|\{[A-Za-z_$][\w.$]*\}/);
  for(const m of source.matchAll(/\{>\s*([A-Za-z0-9_./-]+)\s*\/\}/g))blocks.push({tag:'include',role:'OTHER',start:m.index,end:m.index+m[0].length,admitted:false,reason:'DUST_LITERAL_INCLUDE:'+m[1]});
  for(const m of source.matchAll(/\b(?:src|href)\s*=\s*(['"])([^'"{}]+)\1/g))blocks.push({tag:'asset',role:'OTHER',start:m.index,end:m.index+m[0].length,admitted:false,reason:'LITERAL_ASSET:'+m[2]});
  blocks.push({tag:'template',role:'MARKUP',start:0,end:source.length,admitted:false,reason:'DUST_HOST_SYNTAX_UNINTERPRETED'});
  return {blocks,errors:[]};
}
export function extractContainer(source,key) {
  const kind=/\.(?:ejs|html)(?:\||$)/i.test(key)?'EJS':/\.pug(?:\||$)/i.test(key)?'PUG':/\.dust(?:\||$)/i.test(key)?'DUST':'VUE';
  let result;
  if(kind==='VUE') {result=vueExtract(source);for(const b of result.blocks){b.admitted=result.ordinary.includes(b);b.role=({script:'SCRIPT',template:'TEMPLATE',style:'STYLE'})[b.tag]??'OTHER';}}
  else result=({EJS:ejs,PUG:pugExtract,DUST:dust})[kind](source);
  result.blocks.sort((a,b)=>a.start-b.start||a.end-b.end||a.role.localeCompare(b.role));
  return {...result,kind};
}
export function materialize(source,b) {
  let virtual='',segments=[];
  for(const part of b.parts??[copied(b.start,b.end)]) {
    const text=part.kind==='SOURCE'?source.slice(part.start,part.end):part.text;
    if(!text.length&&part.kind!=='SOURCE')continue;
    segments.push({virtual_start_utf16:virtual.length,virtual_end_utf16:virtual.length+text.length,kind:part.kind,...(part.kind==='SOURCE'?{source_span:{local_span:{start_utf16:part.start,end_utf16:part.end}}}:{reason_code:part.reason_code})});virtual+=text;
  }
  return {virtual,segments};
}
