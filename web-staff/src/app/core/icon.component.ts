import { Component, Input } from '@angular/core';
@Component({
  selector: 'ui-icon',
  template: `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path [attr.d]="paths[name] || paths['pulse']" /></svg>`,
  styles: [':host{display:inline-flex;width:24px;height:24px;flex-shrink:0}svg{width:100%;height:100%}']
})
export class IconComponent {
  @Input() name = '';
  paths: Record<string,string> = {
    pulse: 'M2 12h5l3-8 4 16 3-8h5',
    calendar: 'M4 6h16v15H4z M4 10h16 M8 3v5 M16 3v5',
    book: 'M3 5c4-1 7 0 9 2 2-2 5-3 9-2v14c-4-1-7 0-9 2-2-2-5-3-9-2z M12 7v14',
    message: 'M4 4h16v12H9l-5 4z M8 9h8 M8 12h5',
    spark: 'M12 2l2.5 7.5L22 12l-7.5 2.5L12 22l-2.5-7.5L2 12l7.5-2.5z',
    check: 'M4 12l5 5L20 6',
    user: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z M4 21c0-5 3-8 8-8s8 3 8 8',
    grid: 'M3 3h8v8H3z M14 3h7v8h-7z M3 14h8v7H3z M14 14h7v7h-7z',
    arrow: 'M9 5l7 7-7 7',
    refresh: 'M20 8a8 8 0 1 0 1 8 M20 3v5h-5',
    search: 'M10 17a7 7 0 1 0 0-14 7 7 0 0 0 0 14z M15 15l6 6',
    chart: 'M4 20V4 M4 20h17 M8 16v-5 M13 16V6 M18 16V9',
    alert: 'M9 3h6v6h6v6h-6v6H9v-6H3V9h6z',
    clipboard: 'M6 4h12v17H6z M9 4a3 3 0 0 1 6 0 M9 11h6 M9 15h4',
    swap: 'M4 8h13 M14 4l4 4-4 4 M20 16H7 M10 12l-4 4 4 4'
  };
}
