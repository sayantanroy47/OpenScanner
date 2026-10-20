/* OpenScanner redesign board kit: icons, paper pages, picks. Runs once after the sections are in the page. */
(function () {
  // ---------- icons: the Fold family (24 grid, 1.75 stroke, round caps). 'sp'/'spf' parts take the saffron spark when .on.
  var I = {
    doc: [['M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z'], ['M14 3v4a1 1 0 0 0 1 1h4'], ['M14 3v4a1 1 0 0 0 1 1h4z', 'spf']],
    library: [['M9 5.5V5a2 2 0 0 1 2-2h5.5L20 6.5V15a2 2 0 0 1-2 2h-.5'], ['M13 7H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h8.5a2 2 0 0 0 2-2v-7z'], ['M13 7v4.2a.8.8 0 0 0 .8.8h2.7'], ['M13 7v4.2a.8.8 0 0 0 .8.8h2.7z', 'spf']],
    scan: [['M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2'], ['M7.5 12h9', 'sp']],
    search: [['M4 10.5a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0-13 0z'], ['m15.5 15.5 4.5 4.5'], ['M8 9.5h5M8 12.3h3', 'sp']],
    camera: [['M3.5 8.5A2.5 2.5 0 0 1 6 6h1.8l1.7-2.2h5L16.2 6H18a2.5 2.5 0 0 1 2.5 2.5v8A2.5 2.5 0 0 1 18 19H6a2.5 2.5 0 0 1-2.5-2.5z'], ['M8.5 12.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0z'], ['M17 9.2h.01', 'sp']],
    crop: [['M7 3v12a2 2 0 0 0 2 2h12'], ['M17 21V9a2 2 0 0 0-2-2H3'], ['M11 13l2-2', 'sp']],
    rotate: [['M20 11a8 8 0 1 0-2.3 5.7'], ['M20 5v6h-6'], ['M10 8.5h2.6l1.4 1.4v3.6h-4z', 'sp']],
    trash: [['M4 7h16M9.5 7V5a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1v2'], ['M6 7l1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12'], ['M10 11v6M14 11v6', 'sp']],
    share: [['M20.5 3.5 3.5 10.2l6.8 2.9 2.9 6.8z'], ['m10.3 13.1 10.2-9.6'], ['M20.5 3.5 10.3 13.1l2.9 6.8z', 'spf']],
    flash: [['M13 3 5.5 13.5H11L10 21l7.5-10.5H12z'], ['M13 3 5.5 13.5H11L10 21l7.5-10.5H12z', 'spf']],
    check: [['m5 12.5 4.5 4.5L19 7.5']],
    text: [['M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z'], ['M14 3v4a1 1 0 0 0 1 1h4'], ['M9 12h6M12 12v5', 'sp']],
    receipt: [['M6 3h12v18l-2-1.4-2 1.4-2-1.4-2 1.4-2-1.4L6 21z'], ['M9 8h6M9 11.5h6'], ['M9 15h3.5', 'sp']],
    id: [['M3.5 7a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z'], ['M7.5 11a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0z'], ['M6.3 15.5a3.2 3.2 0 0 1 6 0'], ['M14.5 10h3M14.5 13.5h3', 'sp']],
    book: [['M12 6.5C10 5 7 4.5 4 5v13c3-.5 6 0 8 1.5 2-1.5 5-2 8-1.5V5c-3-.5-6 0-8 1.5z'], ['M12 6.5v13', 'sp']],
    qr: [['M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4z'], ['M14 14h2.5v2.5H14zM17.5 17.5H20V20h-2.5z', 'sp']],
    settings: [['M4 7h16M4 17h16'], ['M13 7a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0z', 'kn'], ['M6.6 17a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0z', 'kn']],
    plus: [['M12 5v14M5 12h14']],
    close: [['M6 6l12 12M18 6 6 18']],
    back: [['M15 5l-7 7 7 7']],
    chev: [['M9 5l7 7-7 7']],
    down: [['M5 9l7 7 7-7']],
    more: [['M5 12h.01M12 12h.01M19 12h.01']],
    morev: [['M12 5h.01M12 12h.01M12 19h.01']],
    folder: [['M3.5 7.5a2 2 0 0 1 2-2h4l2 2.2h7a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z'], ['M3.5 10.5h17', 'sp']],
    tag: [['M3.5 12.3V5.5a2 2 0 0 1 2-2h6.8l8.2 8.2a2 2 0 0 1 0 2.8l-6 6a2 2 0 0 1-2.8 0z'], ['M8 8h.01', 'sp']],
    sort: [['M7 4v16M3.5 16.5 7 20l3.5-3.5'], ['M13 6h7M13 11h5M13 16h3', 'sp']],
    grid: [['M4 4h6.5v6.5H4zM13.5 4H20v6.5h-6.5zM4 13.5h6.5V20H4zM13.5 13.5H20V20h-6.5z']],
    list: [['M9 6h11M9 12h11M9 18h11'], ['M4.5 6h.01M4.5 12h.01M4.5 18h.01', 'sp']],
    undo: [['M9 14 4 9l5-5'], ['M4 9h10.5a5.5 5.5 0 0 1 0 11H11', 'sp']],
    lock: [['M5.5 11a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2z'], ['M8.5 9V7a3.5 3.5 0 0 1 7 0v2'], ['M12 14v2.5', 'sp']],
    pen: [['M4 20l1-4.5L16.5 4a2.1 2.1 0 0 1 3 3L8 18.5z'], ['M14.5 6l3 3', 'sp'], ['M13 20h7']],
    sign: [['M3.5 17c2.5-6 4.5-9 6-9s-1 7 1 7 2.5-4 4-4 1 3 2.5 3 2-1.5 3-2'], ['M3.5 20.5h17', 'sp']],
    merge: [['M6 4v4a4 4 0 0 0 4 4h4a4 4 0 0 1 4 4v4'], ['M18 4v4a4 4 0 0 1-4 4'], ['M15 17l3 3 3-3', 'sp']],
    split: [['M12 3v18'], ['M4 7h5M4 12h5M4 17h5'], ['M15 7h5M15 12h5M15 17h5', 'sp']],
    compress: [['M4 9h16M4 15h16'], ['M12 3v4M9.5 4.5 12 7l2.5-2.5', 'sp'], ['M12 21v-4M9.5 19.5 12 17l2.5 2.5', 'sp']],
    pages: [['M8 3.5h8.5L20 7v10a2 2 0 0 1-2 2'], ['M4 7.5a2 2 0 0 1 2-2h7.5L16 8v11a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z'], ['M7.5 13h5M7.5 16.5h3', 'sp']],
    stamp: [['M8.5 3.5h7l-1 7h-5z'], ['M4 15a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v2H4z'], ['M5 20.5h14', 'sp']],
    mail: [['M3.5 6.5a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z'], ['m4 6.5 8 6 8-6', 'sp']],
    cloud: [['M7 19a4.5 4.5 0 0 1-.8-8.9A6 6 0 0 1 17.8 8.5 5.2 5.2 0 0 1 17 19z'], ['M12 16v-5M9.5 13.5 12 11l2.5 2.5', 'sp']],
    wifi: [['M3 9a14 14 0 0 1 18 0M6 12.5a9.5 9.5 0 0 1 12 0M9 16a5 5 0 0 1 6 0'], ['M12 19.5h.01', 'sp']],
    bell: [['M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15z'], ['M10 20.5a2.2 2.2 0 0 0 4 0', 'sp']],
    clock: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M12 7.5V12l3 2', 'sp']],
    pin: [['M9 3.5h6l-1 6 3.5 3.5H6.5L10 9.5z'], ['M12 13v7.5', 'sp']],
    eye: [['M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z'], ['M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0z', 'sp']],
    table: [['M3.5 5.5a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z'], ['M3.5 9.5h17M3.5 15h17M9.5 9.5v11'], ['M3.5 9.5h17', 'sp']],
    person: [['M8.5 7.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0z'], ['M5 20.5a7 7 0 0 1 14 0', 'sp']],
    coin: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M14.5 8.8c-.6-.8-1.5-1.3-2.6-1.3-1.5 0-2.6.9-2.6 2.1 0 2.9 5.5 1.7 5.5 4.6 0 1.2-1.2 2.2-2.8 2.2-1.2 0-2.2-.5-2.8-1.4M12 6v1.5M12 16.5V18', 'sp']],
    calendar: [['M4 7a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z'], ['M8 3v4M16 3v4M4 10h16'], ['M8 14h3v3H8z', 'sp']],
    import: [['M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5'], ['M4 15.5V18a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2.5', 'sp']],
    download: [['M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5'], ['M4 20h16', 'sp']],
    print: [['M7 8V3.5h10V8'], ['M5 17H4a1 1 0 0 1-1-1v-6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v6a1 1 0 0 1-1 1h-1'], ['M7 14h10v6.5H7z', 'sp']],
    filter: [['M4 6h16M7 12h10M10 18h4']],
    tools: [['M14.5 6.5a4 4 0 0 0 5 5L13 18a2.1 2.1 0 0 1-3-3z'], ['M14.5 6.5 17 4l3 3-2.5 2.5'], ['M5 19l2.5-2.5', 'sp']],
    wand: [['M4 20 15 9'], ['M13.5 7.5l3 3'], ['M18 3v3M16.5 4.5h3M20 9.5v2M19 10.5h2M10 3.5v2M9 4.5h2', 'sp']],
    loop: [['M4 12a8 8 0 0 1 13.7-5.6L20 8.5'], ['M20 4v4.5h-4.5'], ['M20 12a8 8 0 0 1-13.7 5.6L4 15.5M4 20v-4.5h4.5', 'sp']],
    history: [['M4 12a8 8 0 1 0 2.4-5.7L4 8.5'], ['M4 4v4.5h4.5'], ['M12 8v4.5l3 1.8', 'sp']],
    info: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M12 11v5.5'], ['M12 7.8h.01', 'sp']],
    help: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M9.6 9.3a2.5 2.5 0 0 1 4.8.9c0 1.7-2.4 2.1-2.4 3.6'], ['M12 17h.01', 'sp']],
    key: [['M3.5 15.5a4.5 4.5 0 1 0 9 0a4.5 4.5 0 1 0-9 0z'], ['M11.2 12.3 20 3.5M17 6.5l2.5 2.5M14.5 9l1.8 1.8', 'sp']],
    palette: [['M12 3.5a8.5 8.5 0 0 0 0 17c1.4 0 2-.8 2-1.8 0-1.4-1.3-1.7-1.3-3 0-1 .8-1.7 1.8-1.7h2.7a3.3 3.3 0 0 0 3.3-3.3C20.5 6.6 16.7 3.5 12 3.5z'], ['M7.5 12h.01M9.5 8h.01M14 7.5h.01', 'sp']],
    shield: [['M12 3.5 19 6v5.5c0 4.5-3 7.8-7 9-4-1.2-7-4.5-7-9V6z'], ['m9 12 2.2 2.2L15.5 10', 'sp']],
    spark: [['M12 3.5c.6 4.2 2.3 5.9 6.5 6.5-4.2.6-5.9 2.3-6.5 6.5-.6-4.2-2.3-5.9-6.5-6.5 4.2-.6 5.9-2.3 6.5-6.5z'], ['M18.5 15.5c.3 1.6.9 2.2 2.5 2.5-1.6.3-2.2.9-2.5 2.5-.3-1.6-.9-2.2-2.5-2.5 1.6-.3 2.2-.9 2.5-2.5z', 'sp']],
    inbox: [['M3.5 13.5 6 5.5h12l2.5 8V18a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z'], ['M3.5 13.5H8l1.5 2.5h5l1.5-2.5h4.5', 'sp']],
    send: [['M4 12h12'], ['M12 6l6 6-6 6'], ['M20 5v14', 'sp']],
    erase: [['M8.5 20 3.8 15.3a1.8 1.8 0 0 1 0-2.6L13 3.5a1.8 1.8 0 0 1 2.6 0l4.9 4.9a1.8 1.8 0 0 1 0 2.6L11 20.5'], ['M7.5 9.5l7 7', 'sp'], ['M8.5 20.5h12']],
    adjust: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M12 3.5v17'], ['M12 3.5a8.5 8.5 0 0 1 0 17z', 'spf']],
    torch: [['M8 3.5h8v4l-2 3V20h-4v-9.5l-2-3z'], ['M12 13.5v2', 'sp']],
    grid3: [['M4 4h16v16H4zM9.3 4v16M14.7 4v16M4 9.3h16M4 14.7h16']],
    level: [['M3 12h18'], ['M8.5 12a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0z', 'sp']],
    hand: [['M8 13V6.5a1.5 1.5 0 0 1 3 0V11M11 10.5V4.8a1.5 1.5 0 0 1 3 0v5.7M14 10.5V6.3a1.5 1.5 0 0 1 3 0V14a6.5 6.5 0 0 1-6.5 6.5h-.3a6 6 0 0 1-4.6-2.2L3.8 15a1.5 1.5 0 0 1 2.2-2l2 2', 'sp']],
    globe: [['M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0z'], ['M3.5 12h17'], ['M12 3.5c2.4 2.4 3.5 5.2 3.5 8.5s-1.1 6.1-3.5 8.5c-2.4-2.4-3.5-5.2-3.5-8.5S9.6 5.9 12 3.5z', 'sp']],
    star: [['M12 3.5l2.6 5.4 5.9.8-4.3 4.1 1 5.8L12 16.9l-5.2 2.7 1-5.8-4.3-4.1 5.9-.8z'], ['M12 3.5l2.6 5.4 5.9.8-4.3 4.1 1 5.8L12 16.9z', 'spf']],
    dots: [['M6 12h.01M12 12h.01M18 12h.01']],
    copy: [['M8.5 8.5h10a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 8 19v-9'], ['M16 8.5V5.5A1.5 1.5 0 0 0 14.5 4h-9A1.5 1.5 0 0 0 4 5.5v9A1.5 1.5 0 0 0 5.5 16h2.5', 'sp']]
  };
  function ic(n) {
    var d = I[n]; if (!d) { if (window.console) console.warn('icon missing: ' + n); return ''; }
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' +
      d.map(function (p) { return '<path d="' + p[0] + '"' + (p[1] ? ' class="' + p[1] + '"' : '') + '/>'; }).join('') + '</svg>';
  }
  window.osIcon = ic;

  // ---------- paper pages (a 100 x 130 page)
  function rects(kind) {
    var r = []; function R(x, y, w, h, c) { r.push([x, y, w, h, c || 'pl2']); }
    var k;
    if (kind === 'invoice') {
      R(9, 9, 10, 10, 'pl3'); R(23, 9.5, 36, 3.6, 'pl1'); R(23, 15.5, 24, 2.2); R(64, 10, 27, 2.2);
      R(9, 27, 82, 19, 'pl4'); R(14, 31.5, 22, 2.2); R(14, 37, 36, 5.5, 'pl1'); R(66, 39, 20, 2.2);
      for (k = 0; k < 6; k++) { R(9, 57 + k * 8, 44, 2.2); R(75, 57 + k * 8, 16, 2.2); }
      R(9, 107, 82, .8); R(58, 112, 33, 3.6, 'pl1');
    } else if (kind === 'receipt') {
      R(34, 8, 32, 4, 'pl1'); R(40, 15, 20, 2.2);
      for (k = 0; k < 7; k++) { R(22, 27 + k * 6.5, 30, 2.2); R(62, 27 + k * 6.5, 16, 2.2); }
      R(22, 75, 56, .8); R(22, 80, 20, 4, 'pl1'); R(62, 80, 16, 4, 'pl1'); R(30, 93, 40, 2.2);
      for (k = 0; k < 13; k++) R(28 + k * 3.4, 104, k % 3 ? 1.2 : 2.2, 12, 'pl1');
    } else if (kind === 'id') {
      [[14, 12], [14, 55]].forEach(function (p) {
        var x = p[0], y = p[1];
        R(x, y, 72, 35, 'pl4'); R(x, y, 72, 6.3, 'pl3'); R(x + 4.3, y + 9.8, 17.3, 20.3, 'pl5');
        R(x + 26, y + 10.5, 31.7, 3.1, 'pl1'); R(x + 26, y + 16.1, 24.5, 2.4); R(x + 26, y + 21, 36, 2.4); R(x + 26, y + 25.9, 20, 2.4);
      });
      R(14, 101, 40, 2.2); R(14, 107, 28, 2.2);
    } else if (kind === 'book') {
      R(30, 8, 40, 2.6, 'pl1');
      [84, 80, 84, 78, 82, 84, 60, 0, 84, 82, 79, 84, 81, 70, 0, 84, 80, 83, 56].forEach(function (w, i) { if (w) R(8, 18 + i * 5.4, w, 2.2); });
      R(46, 123, 8, 2.2);
    } else if (kind === 'form') {
      R(9, 9, 44, 3.6, 'pl1'); R(9, 15.5, 30, 2.2);
      for (k = 0; k < 5; k++) { R(9, 28 + k * 13, 22, 2.2); R(36, 25 + k * 13, 55, 7, 'pl4'); }
      R(9, 96, 5, 5, 'pl4'); R(17, 97.5, 40, 2.2); R(9, 112, 30, .8, 'pl1'); R(58, 112, 33, .8, 'pl1');
    } else if (kind === 'photo') {
      R(8, 8, 84, 70, 'pl5'); R(8, 84, 50, 3, 'pl1'); R(8, 91, 70, 2.2); R(8, 97, 62, 2.2);
    } else if (kind === 'blank') {
    } else {
      R(9, 9, 10, 10, 'pl3'); R(23, 10, 34, 3.4, 'pl1'); R(23, 16, 22, 2.2);
      [82, 78, 84, 70, 80, 76, 83, 52, 0, 81, 79, 74, 84, 66, 0, 78, 83, 58].forEach(function (w, i) { if (w) R(9, 31 + i * 4.8, w, 2.2); });
      R(9, 120, 26, 3, 'pl1');
    }
    return r;
  }
  function page(kind) {
    return '<svg viewBox="0 0 100 130" preserveAspectRatio="none" aria-hidden="true">' + rects(kind).map(function (a) {
      return '<rect class="' + a[4] + '" x="' + a[0] + '" y="' + a[1] + '" width="' + a[2] + '" height="' + a[3] + '" rx="1"/>';
    }).join('') + '</svg>';
  }
  window.osPage = page;

  function hydrate(root) {
    root.querySelectorAll('[data-i]').forEach(function (el) {
      if (!el.classList.contains('ic')) el.classList.add('ic');
      el.innerHTML = ic(el.getAttribute('data-i'));
    });
    root.querySelectorAll('.sh[data-k]').forEach(function (el) { el.innerHTML = page(el.getAttribute('data-k')); });
    root.querySelectorAll('.stack[data-k]').forEach(function (el) {
      var n = Math.max(1, Math.min(3, parseInt(el.getAttribute('data-n') || '3', 10))), k = el.getAttribute('data-k'), s = '';
      for (var j = 0; j < n; j++) s += '<div class="sh">' + page(j === n - 1 ? k : 'blank') + '</div>';
      var c = el.getAttribute('data-count');
      if (c) s += '<span class="badge">' + c + '</span>';
      el.innerHTML = s;
    });
  }
  hydrate(document);

  // ---------- picks: Yes / Maybe / No per option, with a note
  var opts = Array.prototype.slice.call(document.querySelectorAll('.opt[data-id]'));
  var KEY = 'os-redesign-board-picks';
  var state = { items: {} };
  try { var saved = JSON.parse(localStorage.getItem(KEY) || 'null'); if (saved && saved.items) state = saved; } catch (e) {}

  opts.forEach(function (card) {
    var body = card.querySelector('.body'), id = card.dataset.id;
    if (!body) return;
    body.insertAdjacentHTML('beforeend',
      '<div class="pick" role="group" aria-label="Your pick for ' + id + '">' +
      '<button type="button" data-v="yes" aria-pressed="false"><i class="ic">' + ic('check') + '</i>Yes</button>' +
      '<button type="button" data-v="maybe" aria-pressed="false">Maybe</button>' +
      '<button type="button" data-v="no" aria-pressed="false">No</button></div>' +
      '<div class="note"><input id="note-' + id + '" type="text" maxlength="240" placeholder="Optional: what to change" aria-label="Note for ' + id + '"></div>');
  });

  function item(id) { return state.items[id] || (state.items[id] = { pick: '', note: '' }); }
  function paint(card) {
    var it = state.items[card.dataset.id] || {};
    card.dataset.pick = it.pick || '';
    card.querySelectorAll('.pick button').forEach(function (b) { b.setAttribute('aria-pressed', String(it.pick === b.dataset.v)); });
    var n = card.querySelector('.note input');
    if (n && document.activeElement !== n) n.value = it.note || '';
  }
  function counts() {
    var y = 0, m = 0, no = 0;
    Object.keys(state.items).forEach(function (k) { var p = state.items[k].pick; if (p === 'yes') y++; else if (p === 'maybe') m++; else if (p === 'no') no++; });
    document.getElementById('nYes').textContent = y;
    document.getElementById('nMaybe').textContent = m;
    var c = { all: opts.length, refine: 0, bold: 0, wild: 0, open: 0 };
    opts.forEach(function (o) { c[o.dataset.tier] = (c[o.dataset.tier] || 0) + 1; var it = state.items[o.dataset.id]; if (!it || !it.pick) c.open++; });
    document.querySelectorAll('.filters button').forEach(function (b) { var ct = b.querySelector('.ct'); if (ct) ct.textContent = c[b.dataset.f]; });
  }
  var filter = 'all';
  function applyFilter() {
    opts.forEach(function (o) {
      var it = state.items[o.dataset.id];
      o.hidden = !(filter === 'all' || (filter === 'open' ? !(it && it.pick) : o.dataset.tier === filter));
    });
    document.querySelectorAll('.sec').forEach(function (s) { if (s.querySelector('.opt')) s.hidden = !s.querySelector('.opt:not([hidden])'); });
  }
  function paintAll() { opts.forEach(paint); counts(); applyFilter(); }
  document.querySelectorAll('.filters button').forEach(function (b) {
    b.addEventListener('click', function () {
      filter = b.dataset.f;
      document.querySelectorAll('.filters button').forEach(function (x) { x.setAttribute('aria-pressed', String(x === b)); });
      applyFilter();
    });
  });

  var ref = null, timer = null, writing = false, dirty = false;
  var statusEl = document.getElementById('pdStatus');
  function status(t) { if (statusEl) statusEl.textContent = t; }
  function clean() {
    var out = {};
    Object.keys(state.items).forEach(function (k) { var it = state.items[k]; if (it.pick || it.note) out[k] = { pick: it.pick || '', note: it.note || '' }; });
    return out;
  }
  function save() {
    try { localStorage.setItem(KEY, JSON.stringify(state)); } catch (e) {}
    if (!ref) { status('Picks save in this browser'); return; }
    dirty = true; status('Saving…');
    clearTimeout(timer); timer = setTimeout(flush, 600);
  }
  function titleOf(id) { var c = document.querySelector('.opt[data-id="' + id + '"] h3'); return c ? c.textContent : ''; }
  function flush() {
    timer = null;
    if (writing || !dirty || !ref) return;
    writing = true; dirty = false;
    var items = clean();
    Object.keys(items).forEach(function (k) { items[k].title = titleOf(k); });
    ref.set({ items: items, updatedAt: new Date().toISOString() }).then(function () { status('Saved to this page'); }, function (e) {
      if (e && e.code === 'invalid_argument') ref = null;
      status('Kept in this browser; copy the list to send it');
    }).then(function () { writing = false; if (dirty) flush(); });
  }
  document.addEventListener('click', function (e) {
    var b = e.target.closest('.pick button'); if (!b) return;
    var card = b.closest('.opt'), it = item(card.dataset.id);
    it.pick = it.pick === b.dataset.v ? '' : b.dataset.v;
    paint(card); counts(); if (filter === 'open') applyFilter(); save();
  });
  document.addEventListener('input', function (e) {
    if (!e.target.matches('.note input')) return;
    item(e.target.closest('.opt').dataset.id).note = e.target.value; save();
  });

  function listText() {
    var g = { yes: [], maybe: [], no: [] };
    opts.forEach(function (c) {
      var it = state.items[c.dataset.id]; if (!it || !it.pick) return;
      g[it.pick].push(c.dataset.id + ' ' + titleOf(c.dataset.id) + (it.note ? ' (' + it.note + ')' : ''));
    });
    return 'Yes: ' + (g.yes.join('; ') || 'none') + '\nMaybe: ' + (g.maybe.join('; ') || 'none') + '\nNo: ' + (g.no.join('; ') || 'none');
  }
  var fb = document.getElementById('copyFb'), fbText = document.getElementById('copyText'), btn = document.getElementById('copyBtn');
  if (btn) btn.addEventListener('click', function () {
    var t = listText();
    function fallback() { fb.hidden = false; fbText.value = t; fbText.focus(); fbText.select(); }
    try {
      navigator.clipboard.writeText(t).then(function () { btn.textContent = 'Copied'; setTimeout(function () { btn.textContent = 'Copy list'; }, 1600); fb.hidden = true; }, fallback);
    } catch (e) { fallback(); }
  });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && fb) fb.hidden = true; });

  paintAll();

  (async function () {
    var db = null;
    try { db = window.claude && window.claude.use ? await window.claude.use('db') : null; } catch (e) { db = null; }
    if (!db) return;
    ref = db.doc('redesign/picks');
    status('Saved to this page');
    ref.onSnapshot(function (snap) {
      if (dirty || writing || timer || (snap.metadata && snap.metadata.hasPendingWrites)) return;
      if (!snap.exists) return;
      var d = snap.data() || {};
      var items = JSON.parse(JSON.stringify(d.items || {}));
      Object.keys(items).forEach(function (k) { delete items[k].title; });
      state = { items: items };
      try { localStorage.setItem(KEY, JSON.stringify(state)); } catch (e) {}
      paintAll();
    }, function () { ref = null; status('Picks save in this browser'); });
  })();
})();
