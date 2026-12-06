import { extractBearerToken, verifyFirebaseIdToken } from "./firebaseAuth.ts";
import { HttpError } from "./types.ts";
import type { Env, VerifiedFirebaseUser } from "./types.ts";

interface HighlightDeps {
  nowMs: number;
  nowSec?: () => number;
  fetcher?: typeof fetch;
  overrideKeyByKid?: (kid: string) => Promise<CryptoKey | null>;
  isAdmin?: (uid: string, email?: string, emailVerified?: boolean) => Promise<boolean>;
}
const json = (body: unknown, status=200) => new Response(JSON.stringify(body), {
  status, headers: { "Content-Type":"application/json; charset=utf-8", "Cache-Control":"no-store", "X-Content-Type-Options":"nosniff" },
});
const iso = (ms:number) => new Date(ms).toISOString();
function parse(value:unknown):Record<string,unknown>{
  if(typeof value!=="string") return {};
  try { const data=JSON.parse(value); return data&&typeof data==="object"&&!Array.isArray(data)?data:{}; } catch { return {}; }
}
export function isValidD1HighlightStoryKey(uid:string,value:unknown):value is string {
  return typeof value==="string" && value.length<=1024 && value.startsWith(`users/${uid}/stories/`) &&
    !value.includes("..") && !value.includes("//") && !value.includes("\\") &&
    value.split("/").every(part=>/^[A-Za-z0-9._-]+$/.test(part)&&part!=="."&&part!=="..");
}
function sanitizeStoryItems(uid:string,value:unknown):Record<string,unknown>[] {
  if(value===undefined) return [];
  if(!Array.isArray(value)||value.length>100) throw new HttpError(400,"INVALID_STORY_ITEMS","A highlight can contain at most 100 story items.");
  return value.map((item)=>{
    if(!item||typeof item!=="object"||Array.isArray(item)) throw new HttpError(400,"INVALID_STORY_ITEMS","Invalid story item.");
    const source=item as Record<string,unknown>;
    if(source.userId!==uid || !isValidD1HighlightStoryKey(uid,source.mediaStoragePath)) throw new HttpError(400,"INVALID_STORY_ITEMS","Highlight story items must belong to this profile and reference its R2 stories folder.");
    if(source.mediaType!=="PHOTO"&&source.mediaType!=="VIDEO") throw new HttpError(400,"INVALID_STORY_ITEMS","Highlight story media type must be PHOTO or VIDEO.");
    if(source.thumbnailStoragePath!=null&&!isValidD1HighlightStoryKey(uid,source.thumbnailStoragePath)) throw new HttpError(400,"INVALID_STORY_ITEMS","Invalid highlight thumbnail reference.");
    if(Object.values(source).some(v=>typeof v==="string"&&/^data:[^,]*;base64,/i.test(v))) throw new HttpError(413,"INLINE_MEDIA_NOT_ALLOWED","Highlight media must remain in R2.");
    return {
      id:typeof source.id==="string"?source.id.slice(0,128):"",
      userId:uid,
      authorName:typeof source.authorName==="string"?source.authorName.slice(0,40):"",
      mediaType:source.mediaType,
      mediaStoragePath:source.mediaStoragePath,
      thumbnailStoragePath:typeof source.thumbnailStoragePath==="string"?source.thumbnailStoragePath:null,
      caption:typeof source.caption==="string"?source.caption.slice(0,300):null,
      mediaDurationSec:Math.max(0,Math.min(3600,Number(source.mediaDurationSec??0)||0)),
      createdAt:typeof source.createdAt==="string"?source.createdAt:null,
    };
  });
}
async function auth(request:Request,env:Env,deps:HighlightDeps):Promise<VerifiedFirebaseUser>{
  if(!env.FIREBASE_PROJECT_ID?.trim()) throw new HttpError(500,"SERVER_MISCONFIGURED","Firebase project is not configured.");
  return verifyFirebaseIdToken(extractBearerToken(request),{projectId:env.FIREBASE_PROJECT_ID,nowSec:deps.nowSec?.(),fetcher:deps.fetcher,overrideKeyByKid:deps.overrideKeyByKid});
}
async function canReadOwner(db:D1Database,viewer:string,owner:string,staff=false):Promise<boolean>{
  if(viewer===owner||staff) return true;
  const blocked=await db.prepare("SELECT 1 FROM blocks WHERE (blocker_uid=? AND blocked_uid=?) OR (blocker_uid=? AND blocked_uid=?) LIMIT 1").bind(viewer,owner,owner,viewer).first();
  if(blocked) return false;
  const profile=await db.prepare("SELECT photos_visibility,videos_visibility,info_visibility,discoverable,suspended,test_community_id FROM public_profiles WHERE uid=?").bind(owner).first<{photos_visibility:string;videos_visibility:string;info_visibility:string;discoverable:number;suspended:number;test_community_id:string|null}>();
  if(!profile||profile.suspended===1) return false;
  const privateAccount=profile.photos_visibility!=="EVERYONE"&&profile.videos_visibility!=="EVERYONE"&&profile.info_visibility!=="EVERYONE";
  if(profile.test_community_id){
    const member=await db.prepare("SELECT 1 FROM test_community_members WHERE community_id=? AND user_uid=?").bind(profile.test_community_id,viewer).first();
    if(!member) return false;
  }
  if(!privateAccount&&profile.discoverable!==0) return true;
  return Boolean(await db.prepare("SELECT 1 FROM follows WHERE follower_uid=? AND following_uid=?").bind(viewer,owner).first());
}
export async function handleD1HighlightRequest(request:Request,env:Env,deps:HighlightDeps):Promise<Response>{
  if(!env.DB) throw new HttpError(503,"D1_NOT_CONFIGURED","D1 database binding DB is not available.");
  const user=await auth(request,env,deps),db=env.DB,url=new URL(request.url),path=url.pathname,method=request.method.toUpperCase();
  const staff=deps.isAdmin?await deps.isAdmin(user.uid,user.email,user.emailVerified):false;
  if(path==="/v1/highlights"&&method==="POST"){
    const body=await request.json().catch(()=>null) as Record<string,unknown>|null;
    if(!body||typeof body!=="object"||Array.isArray(body)) throw new HttpError(400,"INVALID_BODY","A highlight object is required.");
    const profile=await db.prepare("SELECT payload FROM public_profiles WHERE uid=?").bind(user.uid).first<{payload:string}>();
    if(!profile) throw new HttpError(409,"PROFILE_REQUIRED","Complete your profile before creating highlights.");
    const title=typeof body.title==="string"?body.title.trim().slice(0,40):"Highlight";
    if(!title) throw new HttpError(400,"INVALID_TITLE","Highlight title is required.");
    const cover=body.coverStoragePath;
    if(cover!=null&&!isValidD1HighlightStoryKey(user.uid,cover)) throw new HttpError(400,"INVALID_MEDIA_REFERENCE","Highlight cover must use your own R2 stories folder.");
    if(typeof cover==="string"&&!await env.KINDRED_PUBLIC.head(cover)) throw new HttpError(400,"MEDIA_NOT_FOUND","Highlight cover was not found in R2.");
    const storyItems=sanitizeStoryItems(user.uid,body.storyItems);
    for(const item of storyItems){
      const mediaKeys=[item.mediaStoragePath,item.thumbnailStoragePath].filter((key):key is string=>typeof key==="string");
      for(const key of mediaKeys) if(!await env.KINDRED_PUBLIC.head(key)) throw new HttpError(400,"MEDIA_NOT_FOUND","A highlight story media object was not found in R2.");
    }
    const id=crypto.randomUUID(),now=iso(deps.nowMs);
    const payload={userId:user.uid,title,coverStoragePath:typeof cover==="string"?cover:null,storyItems,createdAt:now};
    await db.prepare("INSERT INTO story_highlights(id,owner_uid,title,cover_storage_path,payload,created_at) VALUES(?,?,?,?,?,?)")
      .bind(id,user.uid,title,payload.coverStoragePath,JSON.stringify(payload),now).run();
    return json({ok:true,id,highlight:payload},201);
  }
  if(path==="/v1/highlights"&&method==="GET"){
    const owner=url.searchParams.get("authorUid")?.trim()||user.uid;
    if(owner.length>128) throw new HttpError(400,"INVALID_AUTHOR","Invalid highlight owner.");
    if(!await canReadOwner(db,user.uid,owner,staff)) throw new HttpError(404,"NOT_FOUND","Highlights not found.");
    const rows=await db.prepare("SELECT id,owner_uid,created_at,payload FROM story_highlights WHERE owner_uid=? ORDER BY created_at DESC LIMIT 100").bind(owner)
      .all<{id:string;owner_uid:string;created_at:string;payload:string}>();
    return json({ok:true,highlights:rows.results.map(row=>({id:row.id,...parse(row.payload),createdAt:row.created_at}))});
  }
  const match=path.match(/^\/v1\/highlights\/([^/]+)$/);
  if(!match) throw new HttpError(404,"NOT_FOUND","Highlight route not found.");
  const id=decodeURIComponent(match[1]);
  if(!id||id.length>128) throw new HttpError(400,"INVALID_HIGHLIGHT_ID","Invalid highlight identifier.");
  const row=await db.prepare("SELECT id,owner_uid,created_at,payload FROM story_highlights WHERE id=?").bind(id)
    .first<{id:string;owner_uid:string;created_at:string;payload:string}>();
  if(!row) throw new HttpError(404,"NOT_FOUND","Highlight not found.");
  if(method==="GET"){
    if(!await canReadOwner(db,user.uid,row.owner_uid,staff)) throw new HttpError(404,"NOT_FOUND","Highlight not found.");
    return json({ok:true,highlight:{id:row.id,...parse(row.payload),createdAt:row.created_at}});
  }
  if(row.owner_uid!==user.uid){
    if(!staff) throw new HttpError(403,"FORBIDDEN","Only the owner or an administrator can manage this highlight.");
  }
  if(method==="DELETE"){
    await db.prepare("DELETE FROM story_highlights WHERE id=?").bind(id).run();
    return json({ok:true,deleted:true});
  }
  if(method==="PUT"){
    const body=await request.json().catch(()=>null) as Record<string,unknown>|null;
    if(!body||typeof body!=="object"||Array.isArray(body)) throw new HttpError(400,"INVALID_BODY","A highlight object is required.");
    const existing=parse(row.payload);
    const title=body.title===undefined?String(existing.title??"Highlight"):typeof body.title==="string"?body.title.trim().slice(0,40):"";
    if(!title) throw new HttpError(400,"INVALID_TITLE","Highlight title is required.");
    const cover=body.coverStoragePath===undefined?existing.coverStoragePath:body.coverStoragePath;
    if(cover!=null&&!isValidD1HighlightStoryKey(row.owner_uid,cover)) throw new HttpError(400,"INVALID_MEDIA_REFERENCE","Highlight cover must use its owner's R2 stories folder.");
    if(typeof cover==="string"&&!await env.KINDRED_PUBLIC.head(cover)) throw new HttpError(400,"MEDIA_NOT_FOUND","Highlight cover was not found in R2.");
    const storyItems=body.storyItems===undefined?(Array.isArray(existing.storyItems)?existing.storyItems as Record<string,unknown>[]:[]):sanitizeStoryItems(row.owner_uid,body.storyItems);
    if(body.storyItems!==undefined){
      for(const item of storyItems){
        const mediaKeys=[item.mediaStoragePath,item.thumbnailStoragePath].filter((key):key is string=>typeof key==="string");
        for(const key of mediaKeys) if(!await env.KINDRED_PUBLIC.head(key)) throw new HttpError(400,"MEDIA_NOT_FOUND","A highlight story media object was not found in R2.");
      }
    }
    const payload={...existing,userId:row.owner_uid,title,coverStoragePath:typeof cover==="string"?cover:null,storyItems,createdAt:row.created_at};
    await db.prepare("UPDATE story_highlights SET title=?,cover_storage_path=?,payload=? WHERE id=?")
      .bind(title,payload.coverStoragePath,JSON.stringify(payload),id).run();
    return json({ok:true,id,highlight:payload});
  }
  throw new HttpError(405,"METHOD_NOT_ALLOWED","Method not allowed for this highlight route.");
}
