export function identity(value) {
  return value;
}
export function makeBox(Base, seed) {
  return class extends Base {
    read() { return seed; }
  };
}
