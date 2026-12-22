(() => {
  const cands = [...document.querySelectorAll('button,div,span,a')].filter(e => {
    const t = (e.textContent || '').trim();
    return t === '立即登录' && e.offsetParent !== null;
  });
  if (!cands.length) return 'NOT_FOUND';
  cands[0].click();
  return 'CLICKED ' + cands.length;
})()
