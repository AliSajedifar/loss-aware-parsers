<template><span>🙂</span></template>
<script>
import { identity } from './lib.js';
export default { methods: { echo(value) { return identity(value); } } };
</script>
<style>span { display: block; }</style>
