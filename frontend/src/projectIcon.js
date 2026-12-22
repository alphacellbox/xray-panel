// Keep the color when a project is renamed. Only letters and digits enter the SVG.
export function projectIcon(id,name) {
  const words=name.toUpperCase().match(/[\p{L}\p{N}]+/gu) || []
  const initials=words.slice(0,2).map(word=>Array.from(word)[0]).join('') || String(id).slice(-2)
  const single=Array.from(initials).length===1
  const hue=Math.round(id*137.508)%360
  const svg=`<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32" viewBox="0 0 32 32">
    <rect width="32" height="32" rx="7" fill="hsl(${hue},85%,75%)"/>
    <text x="16" y="${single?24:22}" font-family="Arial,sans-serif" font-size="${single?24:16}" font-weight="bold" text-anchor="middle" fill="#0c1428">${initials}</text>
  </svg>`
  return 'data:image/svg+xml,'+encodeURIComponent(svg)
}
