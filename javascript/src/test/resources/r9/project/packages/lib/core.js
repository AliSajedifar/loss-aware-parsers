export const marker = 1;
export function transform(value) { return value; }
export let changing = transform;
changing = replacement;
function replacement(value) { return value + 1; }
