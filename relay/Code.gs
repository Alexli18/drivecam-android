/**
 * DriveCam problem-report relay (Google Apps Script web app).
 * The Android app POSTs {app, title, body}; this script creates a GitHub issue.
 * The GitHub token is stored in Script Properties as GITHUB_TOKEN, never in the app.
 * Deploy: Deploy → New deployment → Web app, Execute as: Me, Who has access: Anyone.
 */
const REPO = 'Alexli18/drivecam-android';
const MAX_PER_HOUR = 30;

function doPost(e) {
  let data;
  try {
    data = JSON.parse(e.postData.contents);
  } catch (err) {
    return reply({ ok: false, error: 'bad request' });
  }
  if (!data || data.app !== 'DriveCam') return reply({ ok: false, error: 'bad request' });

  // Simple global rate limit against spam
  const cache = CacheService.getScriptCache();
  const count = Number(cache.get('count') || 0);
  if (count >= MAX_PER_HOUR) return reply({ ok: false, error: 'too many reports, try later' });
  cache.put('count', String(count + 1), 3600);

  const token = PropertiesService.getScriptProperties().getProperty('GITHUB_TOKEN');
  if (!token) return reply({ ok: false, error: 'relay not configured' });

  const title = String(data.title || 'Problem report').slice(0, 150);
  const body = String(data.body || '').slice(0, 60000) +
    '\n\n_Sent from the DriveCam app._';

  const res = UrlFetchApp.fetch('https://api.github.com/repos/' + REPO + '/issues', {
    method: 'post',
    contentType: 'application/json',
    headers: { Authorization: 'Bearer ' + token, Accept: 'application/vnd.github+json' },
    payload: JSON.stringify({ title: title, body: body }),
    muteHttpExceptions: true
  });
  if (res.getResponseCode() === 201) {
    const issue = JSON.parse(res.getContentText());
    return reply({ ok: true, number: issue.number, url: issue.html_url });
  }
  return reply({ ok: false, error: 'github ' + res.getResponseCode() });
}

function doGet() {
  return reply({ ok: true, service: 'DriveCam report relay' });
}

function reply(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
