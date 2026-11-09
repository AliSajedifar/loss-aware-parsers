export let Base = class Initial {};
Base = class Replacement {};
export class Stable {}
new Base();
new Stable();
