import { Component, Input } from '@angular/core';
@Component({
  selector: 'ui-icon',
  template: `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path [attr.d]="paths[name] || paths['pulse']" /></svg>`,
  styles: [':host{display:inline-flex;width:24px;height:24px;flex-shrink:0}svg{width:100%;height:100%}']
})
export class IconComponent {
  @Input() name = '';
  paths: Record<string,string> = {
    pulse: 'M2 12h5l3-8 4 16 3-8h5',
    book: 'M3 5c4-1 7 0 9 2 2-2 5-3 9-2v14c-4-1-7 0-9 2-2-2-5-3-9-2z M12 7v14',
    message: 'M4 4h16v12H9l-5 4z M8 9h8 M8 12h5',
    spark: 'M12 2l2.5 7.5L22 12l-7.5 2.5L12 22l-2.5-7.5L2 12l7.5-2.5z',
    check: 'M4 12l5 5L20 6',
    user: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z M4 21c0-5 3-8 8-8s8 3 8 8',
    arrow: 'M9 5l7 7-7 7',
    refresh: 'M20 8a8 8 0 1 0 1 8 M20 3v5h-5',
    home: 'M3 11l9-8 9 8 M5 10v11h14V10 M10 21v-6h4v6',
    clipboard: 'M6 4h12v17H6z M9 2h6v4H9z M9 11h6 M9 15h6',
    bell: 'M6 16v-5a6 6 0 1 1 12 0v5l2 3H4z M10 21a2 2 0 0 0 4 0',
    chart: 'M4 20V4 M4 20h17 M8 16v-5 M13 16V6 M18 16V9',
    users: 'M9 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z M2 21c0-5 3-8 7-8s7 3 7 8 M17 5c5 0 6 7 1 8 M19 15c3 1 4 3 4 6',
    share: 'M12 3v13 M7 8l5-5 5 5 M5 13v8h14v-8'
  };
}
