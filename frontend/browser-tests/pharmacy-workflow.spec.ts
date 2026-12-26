import {expect,test} from '@playwright/test';
type RequestRecord={path:string;method:string;body:unknown};
declare global { interface Window { __pharmacyRequests:RequestRecord[] } }
test('pharmacist reviews and dispenses an approved synthetic prescription',async({page})=>{
 await page.goto('/tests/pharmacy-browser.html');
 await expect(page.getByRole('heading',{name:'Pharmacy & inventory'})).toBeVisible();
 const review=page.locator('form').filter({has:page.locator('select[name="decision"]')});
 await review.locator('input[name="note"]').fill('Synthetic independent clinical review');
 await review.getByRole('button',{name:'Review'}).click();
 await expect(page.getByRole('button',{name:'Record dispensing'})).toBeVisible();
 const dispense=page.locator('form').filter({has:page.getByRole('button',{name:'Record dispensing'})});
 await dispense.locator('select[name="lotId"]').selectOption('lot-1');
 await dispense.locator('input[name="quantity"]').fill('1');
 await dispense.locator('input[name="key"]').fill('browser-dispense-1');
 await dispense.getByRole('button',{name:'Record dispensing'}).click();
 await expect(page.getByText('Saved successfully.')).toBeVisible();
 const requests=await page.evaluate(()=>window.__pharmacyRequests);
 expect(requests.find(r=>r.path.endsWith('/review'))?.body).toEqual({approve:true,note:'Synthetic independent clinical review'});
 expect(requests.find(r=>r.path.endsWith('/dispense'))?.body).toEqual({lotId:'lot-1',quantity:'1',idempotencyKey:'browser-dispense-1'});
});
