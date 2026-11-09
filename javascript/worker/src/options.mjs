export function options(profile) {
  if (!['MODULE', 'SCRIPT', 'COMMONJS'].includes(profile.goal) || typeof profile.jsx !== 'boolean') throw new Error('INVALID_SYNTAX_PROFILE');
  return {
    sourceType: profile.goal.toLowerCase(), errorRecovery: true, attachComment: false,
    locations: true, tokens: false, ranges: false, createImportExpressions: true,
    createParenthesizedExpressions: true, plugins: profile.jsx ? ['jsx'] : [],
    ...(profile.goal === 'MODULE' ? { strictMode: true } : {})
  };
}
